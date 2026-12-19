package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"sync"
	"time"

	cxprotocol "github.com/onprs/ByebyeOCS-Chaoxing/protocol"
	pocketuni "github.com/onprs/PocketUni"
	pubridge "github.com/onprs/PocketUni/bridge"
)

const (
	// pocketuniDefaultTimeoutMS 为单跳宿主请求未指定超时时的默认超时时间。
	pocketuniDefaultTimeoutMS = 30_000
	// pocketuniMaxResponseBytes 为单次第二课堂接口响应读取上限（与 PocketUni 客户端对齐）。
	pocketuniMaxResponseBytes = 12 << 20
	// pocketuniMaxEarlyCancelEntries 为提前取消缓存容量上限，避免长期运行无限增长。
	pocketuniMaxEarlyCancelEntries = 256
)

// pocketuniEventHandler 接收 PocketUni 后台抢活动任务产生的有序 JSON 事件。
type pocketuniEventHandler func(handle int64, eventJSON []byte)

type puCallKey struct {
	handle int64
	callID string
}

var (
	puEventSinkMu sync.RWMutex
	puEventSinkFn pocketuniEventHandler

	puRegistry     = pubridge.NewRegistry()
	puEventMu      sync.Mutex
	puEventAdapter = map[int64]*pocketuniEventBridge{}

	puEarlyCancelMu  sync.Mutex
	puEarlyCancelled = map[puCallKey]struct{}{}
)

func setPocketUniEventSink(fn pocketuniEventHandler) {
	puEventSinkMu.Lock()
	puEventSinkFn = fn
	puEventSinkMu.Unlock()
}

func getPocketUniEventSink() pocketuniEventHandler {
	puEventSinkMu.RLock()
	fn := puEventSinkFn
	puEventSinkMu.RUnlock()
	return fn
}

func recordEarlyCancel(handle int64, callID string) {
	if handle <= 0 || callID == "" {
		return
	}
	puEarlyCancelMu.Lock()
	if len(puEarlyCancelled) >= pocketuniMaxEarlyCancelEntries {
		puEarlyCancelled = map[puCallKey]struct{}{}
	}
	puEarlyCancelled[puCallKey{handle: handle, callID: callID}] = struct{}{}
	puEarlyCancelMu.Unlock()
}

func consumeEarlyCancel(handle int64, callID string) bool {
	if handle <= 0 || callID == "" {
		return false
	}
	key := puCallKey{handle: handle, callID: callID}
	puEarlyCancelMu.Lock()
	_, exists := puEarlyCancelled[key]
	if exists {
		delete(puEarlyCancelled, key)
	}
	puEarlyCancelMu.Unlock()
	return exists
}

func clearEarlyCancelForHandle(handle int64) {
	puEarlyCancelMu.Lock()
	for k := range puEarlyCancelled {
		if k.handle == handle {
			delete(puEarlyCancelled, k)
		}
	}
	puEarlyCancelMu.Unlock()
}

// pocketuniEventBridge 将 PocketUni 托管任务事件转发给宿主回调。
type pocketuniEventBridge struct {
	mu     sync.RWMutex
	handle int64
	closed bool
}

func (a *pocketuniEventBridge) setHandle(handle int64) {
	a.mu.Lock()
	a.handle = handle
	a.mu.Unlock()
}

func (a *pocketuniEventBridge) close() {
	a.mu.Lock()
	a.closed = true
	a.mu.Unlock()
}

func (a *pocketuniEventBridge) OnEvent(eventJSON []byte) {
	a.mu.RLock()
	closed := a.closed
	handle := a.handle
	a.mu.RUnlock()
	if closed || handle <= 0 {
		return
	}
	if fn := getPocketUniEventSink(); fn != nil {
		fn(handle, bytes.Clone(eventJSON))
	}
}

// pocketuniHostRoundTripper 将 PocketUni 的 *http.Request 转换为统一单跳线缆请求，
// 委托 Android 宿主 OkHttp 执行并在 ctx 取消时即时中断底层 Call。
type pocketuniHostRoundTripper struct {
	defaultTimeoutMs int64
}

func (rt pocketuniHostRoundTripper) RoundTrip(req *http.Request) (*http.Response, error) {
	if req == nil {
		return nil, errors.New("pocketuni: 上游请求为空")
	}
	if err := req.Context().Err(); err != nil {
		return nil, err
	}

	var bodyBytes []byte
	if req.Body != nil {
		var err error
		bodyBytes, err = io.ReadAll(io.LimitReader(req.Body, maxHostResponseJSONBytes+1))
		_ = req.Body.Close()
		if err != nil {
			return nil, err
		}
		if int64(len(bodyBytes)) > maxHostResponseJSONBytes {
			return nil, errors.New("pocketuni: 请求体超出允许大小上限")
		}
	}

	timeoutMs := rt.defaultTimeoutMs
	if deadline, ok := req.Context().Deadline(); ok {
		remaining := time.Until(deadline).Milliseconds()
		if remaining <= 0 {
			return nil, context.DeadlineExceeded
		}
		if timeoutMs <= 0 || remaining < timeoutMs {
			timeoutMs = remaining
		}
	}
	if timeoutMs <= 0 {
		timeoutMs = pocketuniDefaultTimeoutMS
	}

	headers := make(map[string][]string, len(req.Header))
	for k, vals := range req.Header {
		headers[k] = append([]string(nil), vals...)
	}

	wireReq := cxprotocol.HTTPRequest{
		Method:           req.Method,
		URL:              req.URL.String(),
		Headers:          headers,
		Body:             bodyBytes,
		FollowRedirects:  false,
		MaxRedirects:     0,
		TimeoutMs:        timeoutMs,
		MaxResponseBytes: pocketuniMaxResponseBytes,
	}
	rawReq, err := json.Marshal(wireReq)
	if err != nil {
		return nil, err
	}

	rawResp, err := executeHostHTTPWithContext(req.Context(), "pocketuni", rawReq)
	if err != nil {
		return nil, err
	}
	if int64(len(rawResp)) > maxHostResponseJSONBytes {
		return nil, errors.New("pocketuni: 宿主传输响应超出允许大小上限")
	}

	var wireResp cxprotocol.HTTPResponse
	if err := json.Unmarshal(rawResp, &wireResp); err != nil {
		return nil, err
	}

	respHeaders := make(http.Header, len(wireResp.Headers))
	for k, vals := range wireResp.Headers {
		for _, v := range vals {
			respHeaders.Add(k, v)
		}
	}
	statusText := fmt.Sprintf("%d %s", wireResp.StatusCode, http.StatusText(wireResp.StatusCode))
	return &http.Response{
		StatusCode:    wireResp.StatusCode,
		Status:        statusText,
		Proto:         "HTTP/1.1",
		ProtoMajor:    1,
		ProtoMinor:    1,
		Header:        respHeaders,
		Body:          io.NopCloser(bytes.NewReader(wireResp.Body)),
		ContentLength: int64(len(wireResp.Body)),
		Request:       req,
	}, nil
}

func corePuCreateEngine(configJSON []byte) []byte {
	adapter := &pocketuniEventBridge{}
	hooks := pubridge.HostHooks{
		EventSink: adapter,
	}
	if fn, _ := globalHooks.getTransport(); fn != nil {
		timeoutMs := int64(pocketuniDefaultTimeoutMS)
		var cfg pubridge.RuntimeConfig
		if trimmed := bytes.TrimSpace(configJSON); len(trimmed) > 0 && !bytes.Equal(trimmed, []byte("null")) {
			if err := json.Unmarshal(trimmed, &cfg); err == nil && cfg.TimeoutMS > 0 {
				timeoutMs = int64(cfg.TimeoutMS)
			}
		}
		// 单跳超时由 RoundTrip 结合 req.Context() 与 timeoutMs 控制，同时禁用跨站重定向防止绕过宿主策略。
		hooks.HTTPClient = &http.Client{
			Transport: pocketuniHostRoundTripper{defaultTimeoutMs: timeoutMs},
			CheckRedirect: func(_ *http.Request, _ []*http.Request) error {
				return http.ErrUseLastResponse
			},
		}
	}

	handle, env := puRegistry.CreateEngine(configJSON, hooks)
	if handle > 0 {
		h := int64(handle)
		adapter.setHandle(h)
		puEventMu.Lock()
		puEventAdapter[h] = adapter
		puEventMu.Unlock()
	}
	return env
}

func corePuInvoke(handle int64, callID, method string, payloadJSON []byte) []byte {
	if handle <= 0 {
		return pubridge.MarshalError(callID, pubridge.NewError(pocketuni.CodeRuntimeClosed, "引擎句柄无效或已关闭", http.StatusGone, false))
	}
	if consumeEarlyCancel(handle, callID) {
		return pubridge.MarshalError(callID, context.Canceled)
	}
	eng, ok := puRegistry.Get(uint64(handle))
	if !ok {
		return pubridge.MarshalError(callID, pubridge.NewError(pocketuni.CodeRuntimeClosed, "引擎句柄无效或已关闭", http.StatusGone, false))
	}
	defer consumeEarlyCancel(handle, callID)
	return eng.InvokeMethod(context.Background(), callID, method, payloadJSON)
}

func corePuCancel(handle int64, callID string) bool {
	if handle <= 0 || callID == "" {
		return false
	}
	if puRegistry.Cancel(uint64(handle), callID) {
		return true
	}
	recordEarlyCancel(handle, callID)
	return false
}

func corePuStartJob(handle int64, method string, paramsJSON []byte) []byte {
	if handle <= 0 {
		return pubridge.MarshalError("", pubridge.NewError(pocketuni.CodeRuntimeClosed, "引擎句柄无效或已关闭", http.StatusGone, false))
	}
	return puRegistry.StartJob(uint64(handle), method, paramsJSON)
}

func corePuPollEvents(handle int64, jobID string, afterSeq, waitMs int64) []byte {
	if handle <= 0 {
		return pubridge.MarshalError("", pubridge.NewError(pocketuni.CodeRuntimeClosed, "引擎句柄无效或已关闭", http.StatusGone, false))
	}
	return puRegistry.PollEventsContext(context.Background(), uint64(handle), jobID, afterSeq, waitMs)
}

func corePuStopJob(handle int64, jobID string) []byte {
	if handle <= 0 {
		return pubridge.MarshalError("", pubridge.NewError(pocketuni.CodeRuntimeClosed, "引擎句柄无效或已关闭", http.StatusGone, false))
	}
	return puRegistry.StopJob(uint64(handle), jobID)
}

func corePuCloseEngine(handle int64) []byte {
	if handle <= 0 {
		return pubridge.MarshalOK("", map[string]any{"closed": false})
	}
	clearEarlyCancelForHandle(handle)
	puEventMu.Lock()
	adapter := puEventAdapter[handle]
	delete(puEventAdapter, handle)
	puEventMu.Unlock()
	if adapter != nil {
		adapter.close()
	}
	closed := puRegistry.CloseEngine(uint64(handle))
	return pubridge.MarshalOK("", map[string]any{"closed": closed})
}
