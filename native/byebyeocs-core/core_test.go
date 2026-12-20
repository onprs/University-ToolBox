package main

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/url"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	cxbridge "github.com/onprs/ByebyeOCS-Chaoxing/bridge"
	cxprotocol "github.com/onprs/ByebyeOCS-Chaoxing/protocol"
	tikucontract "github.com/onprs/ByebyeOCS-Tiku/contract"
)

func TestChaoxingAndTikuSharedRuntimeLifecycle(t *testing.T) {
	var transportHits atomic.Int32
	globalHooks.setTransport(
		func(channel, hopID string, reqJSON []byte) ([]byte, error) {
			if hopID == "" {
				t.Errorf("预期非空 hopID")
			}
			transportHits.Add(1)
			var req cxprotocol.HTTPRequest
			if err := json.Unmarshal(reqJSON, &req); err != nil {
				return nil, err
			}
			if channel == "tiku" && strings.HasSuffix(req.URL, "/models?limit=100") {
				body := `{"data":[{"id":"gpt-4o-mini","owned_by":"openai"}],"has_more":false}`
				return json.Marshal(cxprotocol.HTTPResponse{
					StatusCode: http.StatusOK,
					FinalURL:   req.URL,
					Headers:    map[string][]string{"Content-Type": {"application/json"}},
					Body:       []byte(body),
				})
			}
			return json.Marshal(cxprotocol.HTTPResponse{
				StatusCode: http.StatusNotFound,
				FinalURL:   req.URL,
				Headers:    map[string][]string{"Content-Type": {"text/plain"}},
				Body:       []byte("not found"),
			})
		},
		nil,
	)
	defer globalHooks.setTransport(nil, nil)

	// 1. 测试 Chaoxing 引擎创建、离线命令与关闭。
	cxCreateRaw := coreCxCreateEngine([]byte(`{"capabilities":{"allow_read":true}}`))
	var cxCreateResp struct {
		OK   bool `json:"ok"`
		Data struct {
			Handle int64 `json:"handle"`
		} `json:"data"`
	}
	if err := json.Unmarshal(cxCreateRaw, &cxCreateResp); err != nil || !cxCreateResp.OK || cxCreateResp.Data.Handle <= 0 {
		t.Fatalf("创建学习通引擎失败: %s", string(cxCreateRaw))
	}
	cxHandle := cxCreateResp.Data.Handle
	defer coreCxCloseEngine(cxHandle)

	metaRaw := coreCxInvoke(cxHandle, "c-meta", "meta.info", nil)
	if !strings.Contains(string(metaRaw), `"schema_version":"v1"`) {
		t.Fatalf("学习通 meta.info 响应异常: %s", string(metaRaw))
	}

	statusRaw := coreSecretFontStatus()
	if !strings.Contains(string(statusRaw), `"ok":true`) {
		t.Fatalf("secretfont 状态查询失败: %s", string(statusRaw))
	}

	// 2. 测试 Tiku L1 无状态运行时通过统一宿主传输器完成模型发现与缓存键计算。
	tikuCreateRaw := coreTikuCreateRuntime([]byte(`{}`))
	var tikuCreateResp struct {
		OK   bool `json:"ok"`
		Data struct {
			Handle int64 `json:"handle"`
		} `json:"data"`
	}
	if err := json.Unmarshal(tikuCreateRaw, &tikuCreateResp); err != nil || !tikuCreateResp.OK || tikuCreateResp.Data.Handle <= 0 {
		t.Fatalf("创建题库运行时失败: %s", string(tikuCreateRaw))
	}
	tikuHandle := tikuCreateResp.Data.Handle
	defer coreTikuCloseRuntime(tikuHandle)

	discoverReq, _ := json.Marshal(tikucontract.EnvelopeRequest{
		APIVersion: tikucontract.APIVersion,
		CallID:     "tiku-disc-1",
		Method:     "upstream.discover_models",
		Payload:    json.RawMessage(`{"protocol":"openai-chat","base_url":"https://models.example.com/v1","api_key":"sk-test","enrich_vendor":"openai"}`),
	})
	discoverRaw := coreTikuInvoke(tikuHandle, discoverReq)
	if !strings.Contains(string(discoverRaw), `"ok":true`) || !strings.Contains(string(discoverRaw), `"gpt-4o-mini"`) {
		t.Fatalf("题库模型发现失败: %s", string(discoverRaw))
	}
	if transportHits.Load() < 1 {
		t.Fatalf("预期命中宿主传输层回调，实际命中次数为 0")
	}

	cacheKeyReq, _ := json.Marshal(tikucontract.EnvelopeRequest{
		APIVersion: tikucontract.APIVersion,
		CallID:     "tiku-key-1",
		Method:     "question.cache_keys",
		Payload: json.RawMessage(`{
			"question":{"title":"世界卫生组织的英文缩写是？","options":"A. WHO\nB. WTO","type":"single"},
			"target":{"id":"m1","protocol":"openai-chat","base_url":"https://models.example.com/v1","model":"gpt-4o-mini","max_output_tokens":1024},
			"cache_scope":"user",
			"cache_scope_key":"user-scope-123456"
		}`),
	})
	cacheKeyRaw := coreTikuInvoke(tikuHandle, cacheKeyReq)
	if !strings.Contains(string(cacheKeyRaw), `"exact_cache_key"`) {
		t.Fatalf("题库缓存键计算失败: %s", string(cacheKeyRaw))
	}
}

func TestCxErrorJSONContractUsesMessageField(t *testing.T) {
	raw := cxbridge.MarshalError(cxprotocol.Fail(
		cxprotocol.FailureCapabilityMissing,
		cxprotocol.CodeSecretFontRefMissing,
		"尚未加载字形参考库",
	))
	var envelope map[string]any
	if err := json.Unmarshal(raw, &envelope); err != nil {
		t.Fatalf("反序列化错误信封失败: %v", err)
	}
	errObj, ok := envelope["error"].(map[string]any)
	if !ok {
		t.Fatalf("缺少 error 字段: %s", string(raw))
	}
	if msg, _ := errObj["message"].(string); msg != "尚未加载字形参考库" {
		t.Fatalf("预期 error.message='尚未加载字形参考库'，实际=%q (raw=%s)", msg, string(raw))
	}
	if _, hasDetail := errObj["detail"]; hasDetail {
		t.Fatalf("上游 protocol.Error 不应输出 detail 字段: %s", string(raw))
	}
}

func TestContextCancellationTriggersHostHttpCancel(t *testing.T) {
	started := make(chan string, 1)
	cancelled := make(chan string, 1)
	release := make(chan struct{})

	globalHooks.setTransport(
		func(channel, hopID string, reqJSON []byte) ([]byte, error) {
			started <- hopID
			<-release
			return nil, errors.New("canceled by host")
		},
		func(hopID string) {
			cancelled <- hopID
			close(release)
		},
	)
	defer globalHooks.setTransport(nil, nil)

	ctx, cancel := context.WithCancel(context.Background())
	errCh := make(chan error, 1)
	go func() {
		_, err := executeHostHTTPWithContext(ctx, "chaoxing", []byte(`{"method":"GET","url":"https://mooc1.chaoxing.com/"}`))
		errCh <- err
	}()

	var hopID string
	select {
	case hopID = <-started:
	case <-time.After(2 * time.Second):
		t.Fatal("等待传输回调启动超时")
	}
	cancel()

	select {
	case gotCancelHop := <-cancelled:
		if gotCancelHop != hopID {
			t.Fatalf("取消 hopID 不匹配: got=%q want=%q", gotCancelHop, hopID)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("ctx 取消未在预期时间内触发宿主 HTTP 取消回调")
	}

	select {
	case err := <-errCh:
		if !errors.Is(err, context.Canceled) {
			t.Fatalf("预期返回 context.Canceled，实际=%v", err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("executeHostHTTPWithContext 取消后未及时返回")
	}
}

func TestChaoxingUpstreamCompletionAndTeacherSanitization(t *testing.T) {
	globalHooks.setTransport(
		func(channel, hopID string, reqJSON []byte) ([]byte, error) {
			var req cxprotocol.HTTPRequest
			if err := json.Unmarshal(reqJSON, &req); err != nil {
				return nil, err
			}
			var body string
			switch {
			case strings.Contains(req.URL, "courselistdata"):
				body = `<html><body>
					<div class="course">
						<a href="https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/stucoursemiddle?courseid=101&clazzid=202&cpi=303">
							<span class="course-name" title="面向对象程序设计">面向对象程序设计</span>
						</a>
						<p class="color3" title="null">null</p>
						<p class="color3">开课时间：2026-09-01</p>
					</div>
					<div class="course">
						<a href="https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/stucoursemiddle?courseid=102&clazzid=203&cpi=303">
							<span class="course-name" title="习概论">习概论</span>
						</a>
						<p class="color3" title="王老师">王老师</p>
					</div>
				</body></html>`
			case strings.Contains(req.URL, "studentcourse"):
				body = `<html><body>
					<input id="courseId" value="102"/><input id="clazzId" value="203"/><input id="cpi" value="303"/>
					<div class="catalog_level"><ul>
						<li class="chapter_unit">
							<div class="chapter_item" id="cur5001" onclick="toOld('102','5001','203',0)" title="混合任务点章">
								<div class="catalog_name"><span class="catalog_sbar">1.1</span> 混合任务点章</div>
								<span class="catalog_points_yi">2</span>
							</div>
						</li>
						<li class="chapter_unit">
							<div class="chapter_item" id="cur5002" onclick="toOld('102','5002','203',0)" title="目录已完成章">
								<div class="catalog_name"><span class="catalog_sbar">1.2</span> 目录已完成章</div>
								<div class="catalog_task"><div class="catalog_state icon_yiwanc"><span class="bntHoverTips">已完成</span></div></div>
							</div>
						</li>
					</ul></div>
				</body></html>`
			case strings.Contains(req.URL, "studyAjax"):
				chapterID := "5001"
				if parsed, err := url.Parse(req.URL); err == nil && parsed.Query().Get("chapterId") != "" {
					chapterID = parsed.Query().Get("chapterId")
				}
				body = `<html><body><input id="cardcount" value="0"/><iframe src="/knowledge/cards?clazzid=203&courseid=102&knowledgeid=` + chapterID + `&num=0&cpi=303"></iframe></body></html>`
			case strings.Contains(req.URL, "/knowledge/cards") && strings.Contains(req.URL, "knowledgeid=5001"):
				body = `<html><body><script>mArg = {
					"control":true,
					"ut":"s",
					"defaults":{"lastmodifytime":1764123456000,"courseid":"102","clazzId":"203","knowledgeid":"5001","cpi":"303","ktoken":"kt1"},
					"attachments":[
						{"type":"document","jobid":"doc-job-done","jtoken":"t1","property":{"objectid":"doc-obj-done","jobid":"doc-job-done","name":"明白纸.docx"}},
						{"type":"document","job":true,"jobid":"doc-job-pend","jtoken":"t2","property":{"objectid":"doc-obj-pend","jobid":"doc-job-pend","name":"方案.pdf"}},
						{"type":"workid","jobid":"work-done-1","property":{"jobid":"work-done-1","title":"已完成测验"}},
						{"type":"workid","job":true,"jobid":"work-pend-1","enc":"workenc","property":{"jobid":"work-pend-1","title":"待批阅测验"}}
					]
				};</script></body></html>`
			case strings.Contains(req.URL, "/knowledge/cards") && strings.Contains(req.URL, "knowledgeid=5002"):
				body = `<html><body><script>mArg = {
					"defaults":{"lastmodifytime":1764123456000,"courseid":"102","clazzId":"203","knowledgeid":"5002","cpi":"303"},
					"attachments":[
						{"type":"document","jobid":"cat-doc-job","property":{"objectid":"cat-doc-obj","name":"目录推导文档"}},
						{"type":"workid","jobid":"cat-work-job","property":{"title":"目录推导测验"}},
						{"type":"document","objectId":"cat-plain-obj","property":{"name":"普通参考资料"}}
					]
				};</script></body></html>`
			case strings.Contains(req.URL, "/api/work"):
				body = `<html><body><div class="TiMu singleQuesId" data="110001"><div class="Zy_TItle">1. 测验题</div></div><div>本次成绩 95 分 我的答案 A 正确答案 A</div></body></html>`
			default:
				return json.Marshal(cxprotocol.HTTPResponse{
					StatusCode: http.StatusNotFound,
					FinalURL:   req.URL,
					Body:       []byte("not found"),
				})
			}
			return json.Marshal(cxprotocol.HTTPResponse{
				StatusCode: http.StatusOK,
				FinalURL:   req.URL,
				Headers:    map[string][]string{"Content-Type": {"text/html;charset=UTF-8"}},
				Body:       []byte(body),
			})
		},
		nil,
	)
	defer globalHooks.setTransport(nil, nil)

	createRaw := coreCxCreateEngine([]byte(`{"capabilities":{"allow_read":true}}`))
	var created struct {
		OK   bool `json:"ok"`
		Data struct {
			Handle int64 `json:"handle"`
		} `json:"data"`
	}
	if err := json.Unmarshal(createRaw, &created); err != nil || !created.OK {
		t.Fatalf("创建引擎失败: %s", string(createRaw))
	}
	handle := created.Data.Handle
	defer coreCxCloseEngine(handle)

	sessionJSON := `{"cookies":[{"name":"UID","value":"12345","domain":".chaoxing.com","path":"/"}],"user_agent":"TestUA","authorized_by_user":true}`

	// 1. 验证上游 course.list 清洗 "null" 占位教师名，且不误读后续开课时间文本。
	listRaw := coreCxInvoke(handle, "c-list", "course.list", []byte(`{"session":`+sessionJSON+`}`))
	var listResp struct {
		OK   bool `json:"ok"`
		Data struct {
			Courses []cxprotocol.Course `json:"courses"`
		} `json:"data"`
	}
	if err := json.Unmarshal(listRaw, &listResp); err != nil || !listResp.OK || len(listResp.Data.Courses) != 2 {
		t.Fatalf("course.list 异常: %s", string(listRaw))
	}
	if listResp.Data.Courses[0].Teacher != "" {
		t.Fatalf("字面量 null 教师名应清洗为空串且不误读开课时间，实际=%q", listResp.Data.Courses[0].Teacher)
	}
	if listResp.Data.Courses[1].Teacher != "王老师" {
		t.Fatalf("正常教师名不应被修改，实际=%q", listResp.Data.Courses[1].Teacher)
	}

	// 2. 验证上游 course.discover 同时支持卡片 job/control 解析与目录 icon_yiwanc 推导。
	discoverParams := `{"session":` + sessionJSON + `,"course":{"course_id":"102","class_id":"203","cpi":"303"}}`
	discRaw := coreCxInvoke(handle, "c-disc", "course.discover", []byte(discoverParams))
	var discResp struct {
		OK   bool `json:"ok"`
		Data struct {
			Chapters []cxprotocol.Chapter `json:"chapters"`
		} `json:"data"`
	}
	if err := json.Unmarshal(discRaw, &discResp); err != nil || !discResp.OK || len(discResp.Data.Chapters) != 2 {
		t.Fatalf("course.discover 失败: %s", string(discRaw))
	}

	assertAttachment := func(atts []cxprotocol.Attachment, objID string, wantPassed, wantKnown bool) {
		t.Helper()
		for _, att := range atts {
			if att.ObjectID == objID {
				if att.Passed != wantPassed || att.PassedKnown != wantKnown {
					t.Fatalf("附件 %s 状态不符: got=(passed=%v, known=%v) want=(passed=%v, known=%v)",
						objID, att.Passed, att.PassedKnown, wantPassed, wantKnown)
				}
				return
			}
		}
		t.Fatalf("未找到附件 %s", objID)
	}

	ch1Atts := discResp.Data.Chapters[0].Attachments
	assertAttachment(ch1Atts, "doc-obj-done", true, true)
	assertAttachment(ch1Atts, "doc-obj-pend", false, true)
	assertAttachment(ch1Atts, "work-done-1", true, true)
	assertAttachment(ch1Atts, "work-pend-1", false, false)

	ch2Atts := discResp.Data.Chapters[1].Attachments
	assertAttachment(ch2Atts, "cat-doc-obj", true, true)
	assertAttachment(ch2Atts, "cat-work-job", true, true)
	assertAttachment(ch2Atts, "cat-plain-obj", false, false)

	// 3. 验证上游 task.check：已完成文档、未完成文档、省略 task_point_id 的测验核验、目录已完成推导。
	checkTask := func(callID, taskJSON string) cxprotocol.TaskCheck {
		t.Helper()
		raw := coreCxInvoke(handle, callID, "task.check", []byte(`{"session":`+sessionJSON+`,"task":`+taskJSON+`}`))
		var resp struct {
			OK   bool `json:"ok"`
			Data struct {
				Check cxprotocol.TaskCheck `json:"check"`
			} `json:"data"`
		}
		if err := json.Unmarshal(raw, &resp); err != nil || !resp.OK {
			t.Fatalf("task.check(%s) 失败: %s", callID, string(raw))
		}
		return resp.Data.Check
	}

	doneDoc := checkTask("c-doc-done", `{"card_index":0,"course":{"course_id":"102","class_id":"203","cpi":"303"},"chapter_id":"5001","object_id":"doc-obj-done","task_point_id":"doc-job-done"}`)
	if doneDoc.Status != cxprotocol.CheckConfirmed || !doneDoc.Passed {
		t.Fatalf("已完成文档 task.check 预期 confirmed/passed=true，实际=%+v", doneDoc)
	}

	pendDoc := checkTask("c-doc-pend", `{"card_index":0,"course":{"course_id":"102","class_id":"203","cpi":"303"},"chapter_id":"5001","object_id":"doc-obj-pend","task_point_id":"doc-job-pend"}`)
	if pendDoc.Status != cxprotocol.CheckUnconfirmed || pendDoc.Passed {
		t.Fatalf("未完成文档 task.check 预期 unconfirmed/passed=false，实际=%+v", pendDoc)
	}

	quizCheck := checkTask("c-quiz", `{"card_index":0,"course":{"course_id":"102","class_id":"203","cpi":"303"},"chapter_id":"5001","object_id":"work-pend-1"}`)
	if quizCheck.Status != cxprotocol.CheckConfirmed || !quizCheck.Passed || quizCheck.Source != "chaoxing.work" {
		t.Fatalf("省略 task_point_id 的已提交测验 task.check 预期 chaoxing.work/confirmed，实际=%+v", quizCheck)
	}

	catDoc := checkTask("c-cat-doc", `{"card_index":0,"course":{"course_id":"102","class_id":"203","cpi":"303"},"chapter_id":"5002","object_id":"cat-doc-obj","task_point_id":"cat-doc-job"}`)
	if catDoc.Status != cxprotocol.CheckConfirmed || !catDoc.Passed {
		t.Fatalf("无 control 文档经目录 icon_yiwanc 推导 task.check 预期 confirmed/passed=true，实际=%+v", catDoc)
	}
}
