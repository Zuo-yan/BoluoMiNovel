package main

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"log"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"
)

func send(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	json.NewEncoder(w).Encode(value)
}

func fail(w http.ResponseWriter, status int, code string) {
	send(w, status, map[string]string{"error": code})
}

func router(a *authService, fingerprints []string) http.Handler {
	if a.authLimiter == nil {
		a.authLimiter = newAuthStartLimiter()
	}
	if a.feedback == nil {
		a.feedback = newFeedbackService(a.db, a, a.http)
	}
	m := http.NewServeMux()
	m.HandleFunc("GET /live", func(w http.ResponseWriter, r *http.Request) {
		if a.db.PingContext(r.Context()) != nil {
			fail(w, 503, "unavailable")
			return
		}
		send(w, 200, map[string]string{"status": "ok"})
	})
	m.HandleFunc("GET /.well-known/assetlinks.json", func(w http.ResponseWriter, r *http.Request) {
		send(w, 200, []any{map[string]any{
			"relation": []string{"delegate_permission/common.handle_all_urls"},
			"target":   map[string]any{"namespace": "android_app", "package_name": "com.novelai.assistant", "sha256_cert_fingerprints": fingerprints},
		}})
	})
	m.HandleFunc("GET /app/auth", a.appFallback)
	m.HandleFunc("POST /v1/auth/start", a.start)
	m.HandleFunc("POST /v1/auth/result", a.authResult)
	m.HandleFunc("GET /oauth/{provider}/callback", a.callback)
	m.HandleFunc("POST /v1/auth/exchange", a.exchange)
	m.HandleFunc("POST /v1/auth/logout", a.required(a.logout))
	m.HandleFunc("POST /v1/auth/unlink", a.required(a.unlink))
	m.HandleFunc("GET /v1/me", a.required(a.me))
	m.HandleFunc("GET /v1/avatar", a.required(a.photo))
	m.HandleFunc("POST /v1/feedback", a.feedback.handleSubmit)
	m.HandleFunc("GET /v1/vault/key", a.required(func(w http.ResponseWriter, r *http.Request, session accountSession) {
		key, err := (accountStore{a.db, session.accountID}).vaultKey(r.Context())
		if err != nil {
			fail(w, 500, "server_error")
			return
		}
		send(w, 200, map[string]string{"key": key})
	}))
	m.HandleFunc("GET /v1/vault", a.required(func(w http.ResponseWriter, r *http.Request, session accountSession) {
		result, err := (accountStore{a.db, session.accountID}).vault(r.Context())
		if err != nil {
			fail(w, 500, "server_error")
			return
		}
		send(w, 200, result)
	}))
	m.HandleFunc("GET /v1/sync", a.required(func(w http.ResponseWriter, r *http.Request, session accountSession) {
		after, err := strconv.ParseInt(r.URL.Query().Get("after"), 10, 64)
		if err != nil || after < 0 {
			fail(w, 400, "invalid_cursor")
			return
		}
		result, err := (accountStore{a.db, session.accountID}).readPage(r.Context(), after)
		if errors.Is(err, errChanged) {
			fail(w, 409, "preview_changed")
			return
		}
		if err != nil {
			fail(w, 500, "server_error")
			return
		}
		send(w, 200, result)
	}))
	m.HandleFunc("POST /v1/sync", a.required(func(w http.ResponseWriter, r *http.Request, session accountSession) {
		var data pushPayload
		if !decode(w, r, &data, 3<<20) {
			return
		}
		if len(data.Changes) > 64 {
			fail(w, 400, "too_many_changes")
			return
		}
		for _, item := range data.Changes {
			if !validateChange(item) {
				fail(w, 400, "invalid_change")
				return
			}
		}
		err := (accountStore{a.db, session.accountID}).writeBatch(r.Context(), data)
		switch {
		case errors.Is(err, errChanged):
			fail(w, 409, "preview_changed")
		case errors.Is(err, errLimit):
			fail(w, 507, "quota_exceeded")
		case err != nil:
			fail(w, 500, "server_error")
		default:
			w.WriteHeader(204)
		}
	}))
	slots := make(chan struct{}, 64)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("Referrer-Policy", "no-referrer")
		w.Header().Set("X-Content-Type-Options", "nosniff")
		w.Header().Set("Content-Security-Policy", "default-src 'none'; base-uri 'none'; frame-ancestors 'none'")
		select {
		case slots <- struct{}{}:
			defer func() { <-slots }()
			m.ServeHTTP(w, r)
		default:
			fail(w, 503, "try_later")
		}
	})
}

func main() {
	origin := strings.TrimSuffix(os.Getenv("NOVEL_ORIGIN"), "/")
	u, err := url.Parse(origin)
	if err != nil || u.Scheme != "https" || u.Host == "" || u.User != nil || u.Path != "" || u.RawQuery != "" || u.Fragment != "" {
		log.Fatal("NOVEL_ORIGIN requires a bare HTTPS origin")
	}
	path := os.Getenv("NOVEL_DB")
	if path == "" {
		path = "data/novel.sqlite"
	}
	if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
		log.Fatal("database directory unavailable")
	}
	db, err := openStore(path)
	if err != nil {
		log.Fatalf("could not initialize database: %v", err)
	}
	defer db.Close()
	if len(os.Args) == 3 && os.Args[1] == "backup" {
		if backup(context.Background(), db, os.Args[2]) != nil {
			log.Fatal("backup failed")
		}
		return
	}
	fingerprints := strings.Fields(os.Getenv("NOVEL_ANDROID_CERTIFICATES"))
	fingerprintPattern := regexp.MustCompile(`^([0-9A-Fa-f]{2}:){31}[0-9A-Fa-f]{2}$`)
	for _, value := range fingerprints {
		if !fingerprintPattern.MatchString(value) {
			log.Fatal("invalid Android certificate fingerprint")
		}
	}
	a, err := newAuth(context.Background(), db, origin)
	if err != nil {
		log.Fatal("OAuth configuration unavailable")
	}
	a.feedback = newFeedbackService(db, a, a.http)
	go periodicCleanup(a)
	go dailyBackup(db, filepath.Join(filepath.Dir(path), "backups"))
	addr := os.Getenv("NOVEL_LISTEN")
	if addr == "" {
		addr = ":8080"
	}
	server := &http.Server{Addr: addr, Handler: router(a, fingerprints), ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout: 15 * time.Second, WriteTimeout: 30 * time.Second, IdleTimeout: 45 * time.Second, MaxHeaderBytes: 8192}
	log.Printf("cloud service listening on %s", addr)
	log.Fatal(server.ListenAndServe())
}

func periodicCleanup(a *authService) {
	ticker := time.NewTicker(time.Minute)
	defer ticker.Stop()
	for range ticker.C {
		a.cleanupExpired()
	}
}

func dailyBackup(db *sql.DB, dir string) {
	for {
		if err := runDailyBackup(db, dir); err != nil {
			log.Print("scheduled backup failed")
		}
		time.Sleep(time.Hour)
	}
}

func runDailyBackup(db *sql.DB, dir string) error {
	if err := os.MkdirAll(dir, 0700); err != nil {
		return err
	}
	day := time.Now().UTC().Format("2006-01-02")
	target := filepath.Join(dir, "novel-"+day+".sqlite")
	if _, err := os.Stat(target); errors.Is(err, os.ErrNotExist) {
		temp, err := os.MkdirTemp(dir, ".backup-")
		if err != nil {
			return err
		}
		tmp := filepath.Join(temp, "novel.sqlite")
		defer os.Remove(temp)
		defer os.Remove(tmp)
		if err := backup(context.Background(), db, tmp); err != nil {
			return err
		}
		if err := os.Chmod(tmp, 0600); err != nil {
			return err
		}
		if err := os.Rename(tmp, target); err != nil {
			return err
		}
	} else if err != nil {
		return err
	}
	files, err := filepath.Glob(filepath.Join(dir, "novel-????-??-??.sqlite"))
	if err != nil {
		return err
	}
	sort.Strings(files)
	if len(files) > 7 {
		for _, old := range files[:len(files)-7] {
			if err := os.Remove(old); err != nil {
				return err
			}
		}
	}
	_, err = db.Exec("DELETE FROM session WHERE expires<=?", time.Now().Unix())
	return err
}
