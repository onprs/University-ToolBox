// Package main 将 ByebyeOCS-Chaoxing 与 ByebyeOCS-Tiku 聚合至单一 Go 运行时，
// 通过极简句柄接口向 Android JNI 提供协议执行、密文字体还原与 L1 无状态题库求解能力。
package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	cxbridge "github.com/onprs/ByebyeOCS-Chaoxing/bridge"
	cxprotocol "github.com/onprs/ByebyeOCS-Chaoxing/protocol"
	cxsecretfont "github.com/onprs/ByebyeOCS-Chaoxing/secretfont"
	tiku "github.com/onprs/ByebyeOCS-Tiku"
	tikubridge "github.com/onprs/ByebyeOCS-Tiku/bridge"
	tikucontract "github.com/onprs/ByebyeOCS-Tiku/contract"
)

const (
	// coreABIVersion 标识聚合原生桥接协议版本。
	coreABIVersion = 1
	// maxHostResponseJSONBytes 防止宿主回调异常返回超大 JSON 导致内存耗尽。
	maxHostResponseJSONBytes = 24 << 20
)

// HostTransportHandler 由宿主（Android OkHttp）实现的单跳 HTTP 请求回调。
// channel 为 "chaoxing" 或 "tiku"，hopID 唯一标识当前单跳请求以便协作式取消。
type HostTransportHandler func(channel, hopID string, reqJSON []byte) ([]byte, error)

// HostTransportCancelHandler 由宿主实现的在途单跳 HTTP 取消回调（触发 OkHttp Call.cancel）。
type HostTransportCancelHandler func(hopID string)

// HostCacheLoadHandler 从宿主（Room）读取共享章节卡片目录缓存。未命中时返回 nil, nil。
type HostCacheLoadHandler func(key string) ([]byte, error)

// HostCacheStoreHandler 向宿主（Room）写入共享章节卡片目录缓存。
type HostCacheStoreHandler func(key string, entryJSON []byte) error

// HostEventHandler 接收学习通后台托管任务（StartJob）产生的有序 JSON 事件。
type HostEventHandler func(handle int64, eventJSON []byte)

// coreHostHooks 集中托管进程级宿主回调引用，避免散落全局状态。
type coreHostHooks struct {
	mu              sync.RWMutex
	transport       HostTransportHandler
	transportCancel HostTransportCancelHandler
	cacheLoad       HostCacheLoadHandler
	cacheStore      HostCacheStoreHandler
	eventSink       HostEventHandler
}

func (h *coreHostHooks) setTransport(fn HostTransportHandler, cancelFn HostTransportCancelHandler) {
	h.mu.Lock()
	h.transport = fn
	h.transportCancel = cancelFn
	h.mu.Unlock()
}

func (h *coreHostHooks) getTransport() (HostTransportHandler, HostTransportCancelHandler) {
	h.mu.RLock()
	fn, cancelFn := h.transport, h.transportCancel
	h.mu.RUnlock()
	return fn, cancelFn
}

func (h *coreHostHooks) setCache(load HostCacheLoadHandler, store HostCacheStoreHandler) {
	h.mu.Lock()
	h.cacheLoad = load
	h.cacheStore = store
	h.mu.Unlock()
}

func (h *coreHostHooks) getCache() (HostCacheLoadHandler, HostCacheStoreHandler) {
	h.mu.RLock()
	load, store := h.cacheLoad, h.cacheStore
	h.mu.RUnlock()
	return load, store
}

func (h *coreHostHooks) setEventSink(fn HostEventHandler) {
	h.mu.Lock()
	h.eventSink = fn
	h.mu.Unlock()
}

func (h *coreHostHooks) getEventSink() HostEventHandler {
	h.mu.RLock()
	fn := h.eventSink
	h.mu.RUnlock()
	return fn
}

var (
	globalHooks coreHostHooks
	hopSeqGen   atomic.Int64
)

// executeHostHTTPWithContext 执行单跳宿主 HTTP 请求，并在 ctx 取消时立即通知宿主中断在途 OkHttp Call。
func executeHostHTTPWithContext(ctx context.Context, channel string, reqJSON []byte) ([]byte, error) {
	if ctx != nil {
		if err := ctx.Err(); err != nil {
			return nil, err
		}
	}
	fn, cancelFn := globalHooks.getTransport()
	if fn == nil {
		return nil, errors.New("宿主 HTTP 传输器未注册")
	}

	hopID := "hop-" + strconv.FormatInt(hopSeqGen.Add(1), 10)
	var (
		done      chan struct{}
		watcherWg sync.WaitGroup
	)
	if ctx != nil && cancelFn != nil {
		done = make(chan struct{})
		watcherWg.Add(1)
		go func() {
			defer watcherWg.Done()
			select {
			case <-done:
			case <-ctx.Done():
				cancelFn(hopID)
			}
		}()
	}

	resp, err := fn(channel, hopID, reqJSON)
	if done != nil {
		close(done)
		watcherWg.Wait()
	}
	if err != nil {
		if ctx != nil {
			if ctxErr := ctx.Err(); ctxErr != nil {
				return nil, ctxErr
			}
		}
		return nil, err
	}
	if ctx != nil {
		if ctxErr := ctx.Err(); ctxErr != nil {
			return nil, ctxErr
		}
	}
	return resp, nil
}

// chaoxingGoTransport 将宿主回调适配为支持 ctx 取消的 protocol.HTTPTransport。
type chaoxingGoTransport struct{}

func (chaoxingGoTransport) Do(ctx context.Context, req cxprotocol.HTTPRequest) (cxprotocol.HTTPResponse, error) {
	reqJSON, err := json.Marshal(req)
	if err != nil {
		return cxprotocol.HTTPResponse{}, err
	}
	respJSON, err := executeHostHTTPWithContext(ctx, "chaoxing", reqJSON)
	if err != nil {
		return cxprotocol.HTTPResponse{}, err
	}
	if int64(len(respJSON)) > maxHostResponseJSONBytes {
		return cxprotocol.HTTPResponse{}, cxprotocol.Fail(
			cxprotocol.FailureCapabilityMissing,
			cxprotocol.CodeUpstreamResponseLimit,
			"宿主传输响应超出大小上限",
		)
	}
	var resp cxprotocol.HTTPResponse
	if err := json.Unmarshal(respJSON, &resp); err != nil {
		return cxprotocol.HTTPResponse{}, err
	}
	return resp, nil
}

// chaoxingCacheAdapter 将宿主回调适配为 ByebyeOCS-Chaoxing/bridge.HostCache。
type chaoxingCacheAdapter struct{}

func (chaoxingCacheAdapter) LoadCardIndexesJSON(key string) ([]byte, error) {
	load, _ := globalHooks.getCache()
	if load == nil {
		return nil, nil
	}
	return load(key)
}

func (chaoxingCacheAdapter) StoreCardIndexesJSON(key string, entryJSON []byte) error {
	_, store := globalHooks.getCache()
	if store == nil {
		return nil
	}
	return store(key, entryJSON)
}

// chaoxingEventAdapter 将学习通后台任务事件转发至宿主监听回调。
type chaoxingEventAdapter struct {
	mu     sync.RWMutex
	handle int64
	closed bool
}

func (a *chaoxingEventAdapter) setHandle(handle int64) {
	a.mu.Lock()
	a.handle = handle
	a.mu.Unlock()
}

func (a *chaoxingEventAdapter) close() {
	a.mu.Lock()
	a.closed = true
	a.mu.Unlock()
}

func (a *chaoxingEventAdapter) OnEvent(eventJSON []byte) {
	a.mu.RLock()
	closed := a.closed
	handle := a.handle
	a.mu.RUnlock()
	if closed || handle <= 0 {
		return
	}
	if fn := globalHooks.getEventSink(); fn != nil {
		fn(handle, bytes.Clone(eventJSON))
	}
}

// tikuHostHTTPDoer 将 ByebyeOCS-Tiku 的 *http.Request 转换为统一单跳 JSON 并交给宿主 OkHttp 执行。
type tikuHostHTTPDoer struct {
	defaultTimeoutMs int64
	maxResponseBytes int64
}

func (d tikuHostHTTPDoer) Do(req *http.Request) (*http.Response, error) {
	if req == nil {
		return nil, errors.New("上游请求为空")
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
			return nil, errors.New("请求体超出允许大小上限")
		}
	}

	timeoutMs := d.defaultTimeoutMs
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
		timeoutMs = tikucontract.DefaultTimeoutMS
	}

	headers := make(map[string][]string, len(req.Header))
	for k, vals := range req.Header {
		headers[k] = append([]string(nil), vals...)
	}

	maxResp := d.maxResponseBytes
	if maxResp <= 0 {
		maxResp = tikucontract.DefaultMaxResponseBytes
	}

	wireReq := cxprotocol.HTTPRequest{
		Method:           req.Method,
		URL:              req.URL.String(),
		Headers:          headers,
		Body:             bodyBytes,
		FollowRedirects:  false,
		MaxRedirects:     0,
		TimeoutMs:        timeoutMs,
		MaxResponseBytes: maxResp,
	}
	rawReq, err := json.Marshal(wireReq)
	if err != nil {
		return nil, err
	}

	rawResp, err := executeHostHTTPWithContext(req.Context(), "tiku", rawReq)
	if err != nil {
		return nil, err
	}
	if int64(len(rawResp)) > maxHostResponseJSONBytes {
		return nil, errors.New("宿主传输响应超出允许大小上限")
	}

	var wireResp cxprotocol.HTTPResponse
	if err := json.Unmarshal(rawResp, &wireResp); err != nil {
		return nil, err
	}
	// 上游题库端点严禁重定向，防止重定向绕过目标边界或泄露 API Key。
	if wireResp.StatusCode >= 300 && wireResp.StatusCode < 400 {
		return nil, errors.New("上游重定向已拒绝")
	}

	respHeaders := make(http.Header, len(wireResp.Headers))
	for k, vals := range wireResp.Headers {
		for _, v := range vals {
			respHeaders.Add(k, v)
		}
	}
	return &http.Response{
		StatusCode:    wireResp.StatusCode,
		Status:        http.StatusText(wireResp.StatusCode),
		Proto:         "HTTP/1.1",
		ProtoMajor:    1,
		ProtoMinor:    1,
		Header:        respHeaders,
		Body:          io.NopCloser(bytes.NewReader(wireResp.Body)),
		ContentLength: int64(len(wireResp.Body)),
		Request:       req,
	}, nil
}

// 进程内句柄表：学习通使用 cxbridge.DefaultRegistry()，题库使用独立并发安全表。
var (
	cxEventMu       sync.Mutex
	cxEventAdapters = map[int64]*chaoxingEventAdapter{}

	tikuSeqGen   atomic.Int64
	tikuMu       sync.RWMutex
	tikuRuntimes = map[int64]*tikubridge.Dispatcher{}
)

func coreCxCreateEngine(configJSON []byte) []byte {
	adapter := &chaoxingEventAdapter{}
	hooks := cxbridge.HostHooks{
		EventSink: adapter,
	}
	if fn, _ := globalHooks.getTransport(); fn != nil {
		hooks.GoTransport = chaoxingGoTransport{}
	}
	if load, store := globalHooks.getCache(); load != nil || store != nil {
		hooks.Cache = chaoxingCacheAdapter{}
	}
	handle, env := cxbridge.DefaultRegistry().CreateEngine(configJSON, hooks)
	if handle > 0 {
		adapter.setHandle(handle)
		cxEventMu.Lock()
		cxEventAdapters[handle] = adapter
		cxEventMu.Unlock()
	}
	return env
}

func coreCxInvoke(handle int64, callID, method string, paramsJSON []byte) []byte {
	return cxbridge.DefaultRegistry().Invoke(handle, callID, method, paramsJSON)
}

func coreCxCancel(handle int64, id string) []byte {
	return cxbridge.DefaultRegistry().Cancel(handle, id)
}

func coreCxStartJob(handle int64, method string, paramsJSON []byte) []byte {
	return cxbridge.DefaultRegistry().StartJob(handle, method, paramsJSON)
}

func coreCxPollEvents(handle int64, jobID string, afterSeq, waitMs int64) []byte {
	return cxbridge.DefaultRegistry().PollEvents(handle, jobID, afterSeq, waitMs)
}

func coreCxCloseEngine(handle int64) []byte {
	cxEventMu.Lock()
	adapter := cxEventAdapters[handle]
	delete(cxEventAdapters, handle)
	cxEventMu.Unlock()
	if adapter != nil {
		adapter.close()
	}
	return cxbridge.DefaultRegistry().CloseEngine(handle)
}

func coreSecretFontStatus() []byte {
	return cxbridge.MarshalOK(cxsecretfont.CurrentStatus())
}

func coreSecretFontLoadFile(path string) []byte {
	trimmed := strings.TrimSpace(path)
	if trimmed == "" {
		return cxbridge.MarshalError(cxprotocol.Fail(cxprotocol.FailurePermanent, cxprotocol.CodeBridgeInvalidRequest, "字形参考库路径不能为空"))
	}
	ref, err := cxsecretfont.LoadReferenceFile(trimmed)
	if err != nil {
		return cxbridge.MarshalError(cxprotocol.Fail(cxprotocol.FailureCapabilityMissing, cxprotocol.CodeSecretFontRefMissing, "加载字形参考库失败: "+err.Error()))
	}
	cxsecretfont.SetDefaultReference(ref)
	return cxbridge.MarshalOK(map[string]any{
		"entry_count": ref.EntryCount(),
		"byte_size":   ref.ByteSize(),
	})
}

func coreSecretFontRelease() []byte {
	cxsecretfont.ReleaseDefaultReference()
	return cxbridge.MarshalOK(map[string]any{"released": true})
}

func coreTikuCreateRuntime(configJSON []byte) []byte {
	var cfg tikucontract.RuntimeConfig
	if trimmed := bytes.TrimSpace(configJSON); len(trimmed) > 0 && !bytes.Equal(trimmed, []byte("null")) {
		if err := json.Unmarshal(trimmed, &cfg); err != nil {
			out, _ := json.Marshal(tikucontract.EnvelopeResponse{
				APIVersion: tikucontract.APIVersion,
				OK:         false,
				Error:      tikucontract.NewError(tikucontract.CodeInvalidRequest, "题库配置 JSON 无效", http.StatusBadRequest, false),
			})
			return out
		}
	}

	var (
		caller tiku.Caller
		err    error
	)
	if fn, _ := globalHooks.getTransport(); fn != nil {
		cfg.Client.NetworkPolicy = tikucontract.NetworkPolicyCustom
		caller, err = tiku.NewClient(tiku.ClientOptions{
			NetworkPolicy:    tikucontract.NetworkPolicyCustom,
			TimeoutMS:        cfg.Client.TimeoutMS,
			MaxResponseBytes: cfg.Client.MaxResponseBytes,
			HTTPDoer: tikuHostHTTPDoer{
				defaultTimeoutMs: cfg.Client.TimeoutMS,
				maxResponseBytes: cfg.Client.MaxResponseBytes,
			},
		})
		if err != nil {
			out, _ := json.Marshal(tikucontract.EnvelopeResponse{
				APIVersion: tikucontract.APIVersion,
				OK:         false,
				Error:      tikucontract.AsError(err),
			})
			return out
		}
	} else if cfg.Client.NetworkPolicy == "" && !cfg.Client.AllowLoopback && !cfg.Client.AllowFakeIP {
		cfg.Client.NetworkPolicy = tikucontract.NetworkPolicyClientSystem
	}

	disp, err := tikubridge.NewWithDependencies(cfg, caller, nil)
	if err != nil {
		out, _ := json.Marshal(tikucontract.EnvelopeResponse{
			APIVersion: tikucontract.APIVersion,
			OK:         false,
			Error:      tikucontract.AsError(err),
		})
		return out
	}

	handle := tikuSeqGen.Add(1)
	tikuMu.Lock()
	tikuRuntimes[handle] = disp
	tikuMu.Unlock()

	out, _ := json.Marshal(tikucontract.EnvelopeResponse{
		APIVersion: tikucontract.APIVersion,
		OK:         true,
		Data: map[string]any{
			"handle":      handle,
			"abi_version": coreABIVersion,
		},
	})
	return out
}

func coreTikuInvoke(handle int64, reqJSON []byte) []byte {
	tikuMu.RLock()
	disp := tikuRuntimes[handle]
	tikuMu.RUnlock()
	if disp == nil {
		out, _ := json.Marshal(tikucontract.EnvelopeResponse{
			APIVersion: tikucontract.APIVersion,
			OK:         false,
			Error:      tikucontract.NewError(tikucontract.CodeRequestCancelled, "题库运行时句柄无效或已关闭", 499, false),
		})
		return out
	}
	return disp.Invoke(context.Background(), reqJSON)
}

func coreTikuCancel(handle int64, callID string) bool {
	tikuMu.RLock()
	disp := tikuRuntimes[handle]
	tikuMu.RUnlock()
	if disp == nil {
		return false
	}
	return disp.Cancel(callID)
}

func coreTikuCloseRuntime(handle int64) {
	tikuMu.Lock()
	disp := tikuRuntimes[handle]
	delete(tikuRuntimes, handle)
	tikuMu.Unlock()
	if disp != nil {
		disp.Close()
	}
}

func main() {}
