package main

import (
	"net"
	"net/http"
	"net/netip"
	"strings"
	"sync"
	"time"
)

const defaultRateLimiterMaxKeys = 4096

type rateWindow struct {
	limit  int
	window time.Duration
}

// ipRateLimiter enforces sliding-window per-IP request limits with bounded memory.
type ipRateLimiter struct {
	mu        sync.Mutex
	now       func() time.Time
	windows   []rateWindow
	maxWindow time.Duration
	maxKeys   int
	hits      map[string][]time.Time
}

func newIPRateLimiter(windows ...rateWindow) *ipRateLimiter {
	var maxWindow time.Duration
	copied := make([]rateWindow, 0, len(windows))
	for _, w := range windows {
		if w.limit <= 0 || w.window <= 0 {
			continue
		}
		if w.window > maxWindow {
			maxWindow = w.window
		}
		copied = append(copied, w)
	}
	return &ipRateLimiter{
		now:       time.Now,
		windows:   copied,
		maxWindow: maxWindow,
		maxKeys:   defaultRateLimiterMaxKeys,
		hits:      make(map[string][]time.Time),
	}
}

func newAuthStartLimiter() *ipRateLimiter {
	return newIPRateLimiter(
		rateWindow{limit: 30, window: 10 * time.Minute},
		rateWindow{limit: 120, window: 24 * time.Hour},
	)
}

func newFeedbackLimiter() *ipRateLimiter {
	return newIPRateLimiter(
		rateWindow{limit: 5, window: 10 * time.Minute},
		rateWindow{limit: 20, window: 24 * time.Hour},
	)
}

func (l *ipRateLimiter) allow(ip string) bool {
	if l == nil || len(l.windows) == 0 {
		return true
	}
	if ip == "" {
		ip = "unknown"
	}
	now := l.now()
	cutoff := now.Add(-l.maxWindow)

	l.mu.Lock()
	defer l.mu.Unlock()

	if _, exists := l.hits[ip]; !exists && l.maxKeys > 0 && len(l.hits) >= l.maxKeys {
		l.pruneLocked(cutoff)
		if len(l.hits) >= l.maxKeys {
			l.evictOldestLocked()
		}
	}

	recent := pruneTimestamps(l.hits[ip], cutoff)
	for _, w := range l.windows {
		windowStart := now.Add(-w.window)
		count := 0
		for _, ts := range recent {
			if !ts.Before(windowStart) {
				count++
			}
		}
		if count >= w.limit {
			if len(recent) == 0 {
				delete(l.hits, ip)
			} else {
				l.hits[ip] = recent
			}
			return false
		}
	}

	l.hits[ip] = append(recent, now)
	return true
}

func (l *ipRateLimiter) cleanup() {
	if l == nil || l.maxWindow <= 0 {
		return
	}
	cutoff := l.now().Add(-l.maxWindow)
	l.mu.Lock()
	defer l.mu.Unlock()
	l.pruneLocked(cutoff)
}

func (l *ipRateLimiter) pruneLocked(cutoff time.Time) {
	for ip, stamps := range l.hits {
		kept := pruneTimestamps(stamps, cutoff)
		if len(kept) == 0 {
			delete(l.hits, ip)
		} else {
			l.hits[ip] = kept
		}
	}
}

func (l *ipRateLimiter) evictOldestLocked() {
	var oldestKey string
	var oldestTime time.Time
	first := true
	for ip, stamps := range l.hits {
		if len(stamps) == 0 {
			delete(l.hits, ip)
			return
		}
		last := stamps[len(stamps)-1]
		if first || last.Before(oldestTime) {
			oldestKey = ip
			oldestTime = last
			first = false
		}
	}
	if !first {
		delete(l.hits, oldestKey)
	}
}

func pruneTimestamps(stamps []time.Time, cutoff time.Time) []time.Time {
	idx := 0
	for idx < len(stamps) && stamps[idx].Before(cutoff) {
		idx++
	}
	if idx == 0 {
		return stamps
	}
	if idx >= len(stamps) {
		return nil
	}
	kept := make([]time.Time, len(stamps)-idx)
	copy(kept, stamps[idx:])
	return kept
}

// clientIP extracts the real client IP from trusted proxy headers first, falling back to RemoteAddr.
func clientIP(r *http.Request) string {
	if r == nil {
		return "unknown"
	}
	if xff := r.Header.Get("X-Forwarded-For"); xff != "" {
		first, _, _ := strings.Cut(xff, ",")
		if ip := parseNormalizedIP(first); ip != "" {
			return ip
		}
	}
	if xri := r.Header.Get("X-Real-IP"); xri != "" {
		if ip := parseNormalizedIP(xri); ip != "" {
			return ip
		}
	}
	remote := strings.TrimSpace(r.RemoteAddr)
	if host, _, err := net.SplitHostPort(remote); err == nil {
		remote = host
	}
	if ip := parseNormalizedIP(remote); ip != "" {
		return ip
	}
	return "unknown"
}

func parseNormalizedIP(raw string) string {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" {
		return ""
	}
	addr, err := netip.ParseAddr(trimmed)
	if err != nil {
		return ""
	}
	return addr.Unmap().String()
}
