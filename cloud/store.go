package main

import (
	"context"
	"database/sql"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"strings"
	"time"

	_ "modernc.org/sqlite"
)

func openStore(path string) (*sql.DB, error) {
	db, err := sql.Open("sqlite", path)
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1)
	_, err = db.Exec(`
		PRAGMA journal_mode=WAL;
		PRAGMA busy_timeout=5000;
		PRAGMA synchronous=FULL;
		CREATE TABLE IF NOT EXISTS identity (
			provider TEXT PRIMARY KEY, subject TEXT NOT NULL, name TEXT NOT NULL, avatar BLOB
		);
		CREATE TABLE IF NOT EXISTS session (
			token TEXT PRIMARY KEY, provider TEXT NOT NULL, expires INTEGER NOT NULL
		);
		CREATE TABLE IF NOT EXISTS record (
			key TEXT PRIMARY KEY, revision INTEGER NOT NULL UNIQUE,
			stamp INTEGER NOT NULL, value BLOB
		);
		CREATE TABLE IF NOT EXISTS operation (
			id TEXT PRIMARY KEY, revision INTEGER NOT NULL
		);
		CREATE TABLE IF NOT EXISTS sync_clock (
			id INTEGER PRIMARY KEY CHECK(id=1), revision INTEGER NOT NULL
		);
		CREATE TABLE IF NOT EXISTS vault_key (
			id INTEGER PRIMARY KEY CHECK(id=1), key TEXT NOT NULL
		);
		INSERT OR IGNORE INTO sync_clock VALUES(1, 0);
	`)
	if err != nil {
		db.Close()
		return nil, err
	}
	return db, nil
}

type record struct {
	Key      string          `json:"key"`
	Revision int64           `json:"revision"`
	Stamp    int64           `json:"stamp"`
	Value    json.RawMessage `json:"value"`
}

type mutation struct {
	Op    string          `json:"op"`
	Key   string          `json:"key"`
	Base  int64           `json:"base"`
	Stamp int64           `json:"stamp"`
	Value json.RawMessage `json:"value"`
}

type pushPayload struct {
	Preview *int64     `json:"preview,omitempty"`
	Changes []mutation `json:"changes"`
}

type page struct {
	Next    int64    `json:"next"`
	Head    int64    `json:"head"`
	Changes []record `json:"changes"`
}

var errChanged = errors.New("preview changed")
var errLimit = errors.New("storage quota exceeded")

func readPage(ctx context.Context, db *sql.DB, after int64) (page, error) {
	result := page{Next: after, Changes: []record{}}
	tx, err := db.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return result, err
	}
	defer tx.Rollback()
	if err := tx.QueryRowContext(ctx, "SELECT revision FROM sync_clock WHERE id=1").Scan(&result.Head); err != nil {
		return result, err
	}
	if after > result.Head {
		return result, errChanged
	}
	rows, err := tx.QueryContext(ctx,
		"SELECT key,revision,stamp,value FROM record WHERE revision>? ORDER BY revision LIMIT 64", after)
	if err != nil {
		return result, err
	}
	defer rows.Close()
	bytes := 0
	for rows.Next() {
		var item record
		var value []byte
		if err := rows.Scan(&item.Key, &item.Revision, &item.Stamp, &value); err != nil {
			return result, err
		}
		if bytes+len(value) > 2<<20 && len(result.Changes) > 0 {
			break
		}
		bytes += len(value)
		item.Value = value
		result.Changes = append(result.Changes, item)
		result.Next = item.Revision
	}
	if err := rows.Err(); err != nil {
		return result, err
	}
	if len(result.Changes) == 0 {
		result.Next = result.Head
	}
	return result, nil
}

func writeBatch(ctx context.Context, db *sql.DB, data pushPayload) error {
	tx, err := db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var head int64
	if err = tx.QueryRowContext(ctx, "SELECT revision FROM sync_clock WHERE id=1").Scan(&head); err != nil {
		return err
	}
	if data.Preview != nil && *data.Preview != head {
		return errChanged
	}
	var size int64
	if err = tx.QueryRowContext(ctx, "SELECT COALESCE(SUM(length(value)),0) FROM record").Scan(&size); err != nil {
		return err
	}
	for _, change := range data.Changes {
		var seen int64
		err = tx.QueryRowContext(ctx, "SELECT revision FROM operation WHERE id=?", change.Op).Scan(&seen)
		if err == nil {
			continue
		}
		if err != sql.ErrNoRows {
			return err
		}
		var current record
		var value []byte
		err = tx.QueryRowContext(ctx, "SELECT revision,stamp,value FROM record WHERE key=?", change.Key).
			Scan(&current.Revision, &current.Stamp, &value)
		if err != nil && err != sql.ErrNoRows {
			return err
		}
		current.Value = value
		if change.Base > head {
			return errChanged
		}
		if change.Stamp > time.Now().Add(5*time.Minute).UnixMilli() {
			change.Stamp = time.Now().UnixMilli()
		}
		revision := current.Revision
		conflict := current.Revision != change.Base && current.Revision != 0
		deleted := len(change.Value) == 0 || string(change.Value) == "null"
		if deleted {
			change.Value = nil
		}
		if conflict && strings.HasPrefix(change.Key, "vault/") {
			return errChanged
		} else if conflict && current.Value == nil {
			// A pending edit from an older base cannot resurrect a deleted record.
		} else if conflict && !deleted && isDraft(change.Key) && string(change.Value) != string(current.Value) {
			head++
			revision = head
			size += int64(len(change.Value))
			if _, err = tx.ExecContext(ctx, "INSERT INTO record VALUES(?,?,?,?)",
				"conflict/"+change.Op+"/"+change.Key, head, change.Stamp, []byte(change.Value)); err != nil {
				return err
			}
		} else if (!conflict || deleted || change.Stamp > current.Stamp) &&
			(string(change.Value) != string(current.Value) || change.Stamp != current.Stamp) {
			head++
			revision = head
			size += int64(len(change.Value) - len(current.Value))
			if _, err = tx.ExecContext(ctx, `INSERT INTO record VALUES(?,?,?,?)
				ON CONFLICT(key) DO UPDATE SET revision=excluded.revision, stamp=excluded.stamp,value=excluded.value`,
				change.Key, head, change.Stamp, []byte(change.Value)); err != nil {
				return err
			}
		}
		if size > 512<<20 {
			return errLimit
		}
		if _, err = tx.ExecContext(ctx, "INSERT INTO operation VALUES(?,?)", change.Op, revision); err != nil {
			return err
		}
	}
	if _, err = tx.ExecContext(ctx, "UPDATE sync_clock SET revision=? WHERE id=1", head); err != nil {
		return err
	}
	return tx.Commit()
}

func isDraft(key string) bool {
	return strings.HasPrefix(key, "project/") || strings.HasPrefix(key, "outline/") || strings.HasPrefix(key, "chapter/")
}

func validateChange(change mutation) bool {
	if len(change.Op) != 36 || len(change.Key) > 240 || change.Stamp < 0 || change.Base < 0 ||
		len(change.Value) > 1<<20 || !json.Valid(change.Value) {
		return false
	}
	if strings.ContainsAny(change.Key, "\x00\r\n") {
		return false
	}
	kind, id, found := strings.Cut(change.Key, "/")
	if !found || id == "" {
		return false
	}
	switch kind {
	case "book", "progress", "category", "bookmark", "chat", "outline", "discussion", "chapter", "project", "message", "note", "prefs":
		return strings.HasPrefix(string(change.Value), "{") || string(change.Value) == "null"
	case "vault":
		return id == "root" && validVaultValue(change.Value)
	case "conflict":
		return string(change.Value) == "null"
	}
	return false
}

func validVaultValue(value json.RawMessage) bool {
	if string(value) == "null" {
		return true
	}
	type part struct {
		Nonce      string `json:"nonce"`
		Ciphertext string `json:"ciphertext"`
	}
	var envelope struct {
		Version    int    `json:"version"`
		Generation string `json:"generation"`
		Salt       string `json:"salt"`
		WrappedKey *part  `json:"wrappedKey"`
		Encrypted  part   `json:"encrypted"`
	}
	decoder := json.NewDecoder(strings.NewReader(string(value)))
	decoder.DisallowUnknownFields()
	if decoder.Decode(&envelope) != nil || len(envelope.Generation) != 36 {
		return false
	}
	length := func(raw string) int {
		data, err := base64.RawURLEncoding.DecodeString(raw)
		if err != nil {
			return -1
		}
		return len(data)
	}
	encryptedValid := length(envelope.Encrypted.Nonce) == 12 && length(envelope.Encrypted.Ciphertext) >= 16
	switch envelope.Version {
	case 1:
		return envelope.WrappedKey != nil &&
			length(envelope.Salt) == 16 &&
			length(envelope.WrappedKey.Nonce) == 12 &&
			length(envelope.WrappedKey.Ciphertext) == 48 &&
			encryptedValid
	case 2:
		return envelope.Salt == "" && envelope.WrappedKey == nil && encryptedValid
	default:
		return false
	}
}

func getOrCreateVaultKey(ctx context.Context, db *sql.DB) (string, error) {
	var key string
	err := db.QueryRowContext(ctx, "SELECT key FROM vault_key WHERE id=1").Scan(&key)
	if err == nil && key != "" {
		return key, nil
	}
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return "", err
	}
	generated := randomToken()
	if _, err := db.ExecContext(ctx, "INSERT OR IGNORE INTO vault_key(id, key) VALUES(1, ?)", generated); err != nil {
		return "", err
	}
	if err := db.QueryRowContext(ctx, "SELECT key FROM vault_key WHERE id=1").Scan(&key); err != nil {
		return "", err
	}
	return key, nil
}

func backup(ctx context.Context, db *sql.DB, path string) error {
	if _, err := db.ExecContext(ctx, "VACUUM INTO ?", path); err != nil {
		return fmt.Errorf("sqlite backup: %w", err)
	}
	return nil
}
