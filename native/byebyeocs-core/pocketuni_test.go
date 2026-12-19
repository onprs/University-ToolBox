package main

import (
	"encoding/json"
	"net/http"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	cxprotocol "github.com/onprs/ByebyeOCS-Chaoxing/protocol"
)

func TestPocketUniRuntimeLifecycleAndHostTransport(t *testing.T) {
	var puHits atomic.Int32
	globalHooks.setTransport(
		func(channel, hopID string, reqJSON []byte) ([]byte, error) {
			if channel != "pocketuni" {
				t.Errorf("预期 pocketuni 通道，实际=%q", channel)
			}
			if hopID == "" {
				t.Errorf("预期非空 hopID")
			}
			puHits.Add(1)
			var req cxprotocol.HTTPRequest
			if err := json.Unmarshal(reqJSON, &req); err != nil {
				return nil, err
			}
			if strings.HasSuffix(req.URL, "/uc/school/list") {
				body := `{"code":0,"message":"ok","data":{"list":[{"id":1001,"name":"测试大学","short":"csdx"}]}}`
				return json.Marshal(cxprotocol.HTTPResponse{
					StatusCode: http.StatusOK,
					FinalURL:   req.URL,
					Headers:    map[string][]string{"Content-Type": {"application/json"}},
					Body:       []byte(body),
				})
			}
			if strings.HasSuffix(req.URL, "/apis/activity/info") {
				body := `{"code":0,"message":"ok","data":{"baseInfo":{"name":"学术讲座","statusName":"报名中","joinStartTime":"2026-01-01 09:00:00","joinEndTime":"2099-12-31 23:59:59","allowUserCount":100,"joinUserCount":10,"joinType":1},"userStatus":{"hasJoin":0},"buttonInfo":[{"name":"收藏","event":"collect"},{"name":"报名","event":"join"}]}}`
				return json.Marshal(cxprotocol.HTTPResponse{
					StatusCode: http.StatusOK,
					FinalURL:   req.URL,
					Headers:    map[string][]string{"Content-Type": {"application/json"}},
					Body:       []byte(body),
				})
			}
			if strings.HasSuffix(req.URL, "/activity/join-material/info") {
				body := `{"code":0,"message":"ok","data":{"list":[]}}`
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

	eventCh := make(chan string, 8)
	setPocketUniEventSink(func(handle int64, eventJSON []byte) {
		if handle > 0 {
			eventCh <- string(eventJSON)
		}
	})
	defer setPocketUniEventSink(nil)

	createRaw := corePuCreateEngine([]byte(`{"device":"android"}`))
	var createResp struct {
		OK   bool `json:"ok"`
		Data struct {
			Handle int64 `json:"handle"`
		} `json:"data"`
	}
	if err := json.Unmarshal(createRaw, &createResp); err != nil || !createResp.OK || createResp.Data.Handle <= 0 {
		t.Fatalf("创建 PocketUni 引擎失败: %s", string(createRaw))
	}
	handle := createResp.Data.Handle
	defer corePuCloseEngine(handle)

	// 1. 查询元信息
	metaRaw := corePuInvoke(handle, "pu-meta", "meta.info", nil)
	if !strings.Contains(string(metaRaw), `"api_version":"v1"`) {
		t.Fatalf("PocketUni meta.info 响应异常: %s", string(metaRaw))
	}

	// 2. 通过宿主传输查询学校列表
	schoolsRaw := corePuInvoke(handle, "pu-schools", "school.list", nil)
	if !strings.Contains(string(schoolsRaw), `"测试大学"`) {
		t.Fatalf("学校列表查询失败: %s", string(schoolsRaw))
	}
	if puHits.Load() < 1 {
		t.Fatalf("预期命中宿主 pocketuni 传输通道")
	}

	// 3. 启动演练模式抢活动后台任务并验证事件推送与长轮询
	startRaw := corePuStartJob(handle, "grab.run", []byte(`{"ids":[9901],"dry_run":true,"once":true}`))
	var startResp struct {
		OK   bool `json:"ok"`
		Data struct {
			JobID string `json:"job_id"`
		} `json:"data"`
	}
	if err := json.Unmarshal(startRaw, &startResp); err != nil || !startResp.OK || startResp.Data.JobID == "" {
		t.Fatalf("启动抢活动任务失败: %s", string(startRaw))
	}

	gotDryRun := false
	deadline := time.After(3 * time.Second)
	for !gotDryRun {
		select {
		case ev := <-eventCh:
			if strings.Contains(ev, `"dry_run"`) || strings.Contains(ev, `"completed"`) {
				gotDryRun = true
			}
		case <-deadline:
			t.Fatal("等待抢活动演练事件超时")
		}
	}

	pollRaw := corePuPollEvents(handle, startResp.Data.JobID, 0, 2000)
	if !strings.Contains(string(pollRaw), `"ok":true`) {
		t.Fatalf("轮询抢活动事件失败: %s", string(pollRaw))
	}

	// 4. 验证提前取消（Cancel 早于 Invoke 到达）不会丢失取消信号
	corePuCancel(handle, "early-cancel-1")
	cancelledRaw := corePuInvoke(handle, "early-cancel-1", "meta.info", nil)
	if !strings.Contains(string(cancelledRaw), `"code":"cancelled"`) {
		t.Fatalf("预期命中提前取消返回 cancelled，实际=%s", string(cancelledRaw))
	}
}
