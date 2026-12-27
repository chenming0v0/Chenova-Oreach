// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
)

type entry struct {
	owner uint64
	value any
}
type cancellation struct {
	ctx    context.Context
	cancel context.CancelFunc
}
type Runtime struct {
	mu      sync.Mutex
	next    uint64
	entries map[uint64]entry
	dirs    map[string]bool
}

func NewRuntime() *Runtime {
	return &Runtime{entries: make(map[uint64]entry), dirs: make(map[string]bool)}
}
func (r *Runtime) add(owner uint64, value any) (uint64, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if len(r.entries) >= MaxHandles {
		return 0, fail("resource_limit")
	}
	if owner != 0 {
		e, ok := r.entries[owner]
		if !ok {
			return 0, fail("closed")
		}
		n, ok := e.value.(*node)
		if !ok || n.closed.Load() {
			return 0, fail("closed")
		}
	}
	r.next++
	r.entries[r.next] = entry{owner, value}
	return r.next, nil
}
func (r *Runtime) get(id uint64) (entry, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	e, ok := r.entries[id]
	if !ok {
		return entry{}, fail("invalid_handle")
	}
	return e, nil
}
func (r *Runtime) getNode(id uint64) (*node, error) {
	e, err := r.get(id)
	if err != nil {
		return nil, err
	}
	n, ok := e.value.(*node)
	if !ok {
		return nil, fail("invalid_handle")
	}
	return n, nil
}
func closeValue(v any) {
	switch x := v.(type) {
	case *node:
		x.stop()
	case *cancellation:
		x.cancel()
	case io.Closer:
		_ = x.Close()
	}
}
func (r *Runtime) Close(id uint64) {
	r.mu.Lock()
	e, ok := r.entries[id]
	delete(r.entries, id)
	r.mu.Unlock()
	if ok {
		closeValue(e.value)
	}
}
func (r *Runtime) closeOwned(owner uint64) {
	var values []any
	r.mu.Lock()
	for id, e := range r.entries {
		if e.owner == owner {
			values = append(values, e.value)
			delete(r.entries, id)
		}
	}
	r.mu.Unlock()
	for _, v := range values {
		closeValue(v)
	}
}
func dirKey(path string) string {
	path = filepath.Clean(path)
	if runtime.GOOS == "windows" {
		path = strings.ToLower(path)
	}
	return path
}
func (r *Runtime) context(req Request) (context.Context, context.CancelFunc, error) {
	d, err := timeout(req.TimeoutMS)
	if err != nil {
		return nil, nil, err
	}
	parent := context.Background()
	if req.CancelID != 0 {
		e, err := r.get(req.CancelID)
		if err != nil {
			return nil, nil, err
		}
		c, ok := e.value.(*cancellation)
		if !ok {
			return nil, nil, fail("invalid_handle")
		}
		parent = c.ctx
	}
	ctx, cancel := context.WithTimeout(parent, d)
	return ctx, cancel, nil
}
func (r *Runtime) JSON(input []byte) []byte {
	var req Request
	decoder := json.NewDecoder(bytes.NewReader(input))
	decoder.DisallowUnknownFields()
	var value any
	var err error
	if len(input) > MaxJSON || decoder.Decode(&req) != nil {
		err = fail("invalid_request")
	} else {
		var extra any
		if decoder.Decode(&extra) != io.EOF {
			err = fail("invalid_request")
		} else {
			value, err = r.Call(req)
		}
	}
	out, _ := json.Marshal(Response{OK: err == nil, Result: value, Error: publicError(err)})
	return out
}
func (r *Runtime) Call(req Request) (any, error) {
	switch req.Op {
	case "udp_statistics":
		return r.udpStatistics(req.Handle)
	case "assist_key", "assist_listen", "assist_connect":
		ctx, cancel, err := r.context(req)
		if err != nil {
			return nil, err
		}
		defer cancel()
		return r.assist(ctx, req)
	case "network_update":
		if req.NetworkState == nil {
			return nil, fail("invalid_request")
		}
		return struct{}{}, r.network(*req.NetworkState)
	case "create":
		if req.Config == nil {
			return nil, fail("invalid_request")
		}
		return r.create(*req.Config)
	case "cancel_new":
		ctx, cancel := context.WithCancel(context.Background())
		id, err := r.add(0, &cancellation{ctx, cancel})
		if err != nil {
			cancel()
		}
		return HandleResult{Handle: id}, err
	case "cancel":
		e, err := r.get(req.Handle)
		if err != nil {
			return nil, err
		}
		c, ok := e.value.(*cancellation)
		if !ok {
			return nil, fail("invalid_handle")
		}
		c.cancel()
		return struct{}{}, nil
	case "close":
		r.Close(req.Handle)
		return struct{}{}, nil
	}
	switch req.Op {
	case "start", "snapshot", "stop", "login_interactive", "login_auth_key", "logout", "rename", "ping", "dial", "listen", "accept":
	default:
		return nil, fail("invalid_request")
	}
	ctx, cancel, err := r.context(req)
	if err != nil {
		return nil, err
	}
	defer cancel()
	if err = ctx.Err(); err != nil {
		return nil, err
	}
	if req.Op == "accept" {
		return r.accept(ctx, req.Handle)
	}
	n, err := r.getNode(req.Handle)
	if err != nil {
		return nil, err
	}
	if req.Op == "stop" {
		n.stop()
		select {
		case <-n.stopped:
			return emptySnapshot(), n.stopErr
		case <-ctx.Done():
			return nil, ctx.Err()
		}
	}
	if req.Op == "snapshot" && n.closed.Load() {
		return emptySnapshot(), nil
	}
	ctx, end := n.context(ctx)
	defer end()
	if err = n.start(ctx); err != nil {
		return nil, err
	}
	switch req.Op {
	case "start", "snapshot":
		return n.snapshot(ctx)
	case "login_interactive", "login_auth_key", "logout":
		return n.auth(ctx, req.Op, req.AuthKey)
	case "rename":
		return n.rename(ctx, req.Hostname)
	case "ping":
		return n.ping(ctx, req.PeerID, req.IP)
	case "dial":
		return r.dial(ctx, n, req)
	case "listen":
		return r.listen(ctx, n, req)
	default:
		return nil, fail("invalid_request")
	}
}
