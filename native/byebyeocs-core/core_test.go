package main

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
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
