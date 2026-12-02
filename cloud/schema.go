package main

import (
	"database/sql"
	"fmt"
)

// This ID is also used by clients upgrading from the single-account service.
const legacyAccountID = "legacy"

const accountSchema = `
	CREATE TABLE account (
		id TEXT PRIMARY KEY NOT NULL
	);
	CREATE TABLE identity (
		account_id TEXT NOT NULL REFERENCES account(id),
		provider TEXT NOT NULL, subject TEXT NOT NULL, name TEXT NOT NULL, avatar BLOB,
		PRIMARY KEY (provider, subject), UNIQUE (account_id, provider)
	);
	CREATE TABLE session (
		token TEXT PRIMARY KEY NOT NULL, account_id TEXT NOT NULL, provider TEXT NOT NULL, expires INTEGER NOT NULL,
		FOREIGN KEY (account_id, provider) REFERENCES identity(account_id, provider)
	);
	CREATE TABLE record (
		account_id TEXT NOT NULL REFERENCES account(id),
		key TEXT NOT NULL, revision INTEGER NOT NULL, stamp INTEGER NOT NULL, value BLOB,
		PRIMARY KEY (account_id, key), UNIQUE (account_id, revision)
	);
	CREATE TABLE operation (
		account_id TEXT NOT NULL REFERENCES account(id), id TEXT NOT NULL, revision INTEGER NOT NULL,
		PRIMARY KEY (account_id, id)
	);
	CREATE TABLE sync_clock (
		account_id TEXT PRIMARY KEY NOT NULL REFERENCES account(id), revision INTEGER NOT NULL
	);
	CREATE TABLE vault_key (
		account_id TEXT PRIMARY KEY NOT NULL REFERENCES account(id), key TEXT NOT NULL
	);`

const feedbackSchema = `
	CREATE TABLE IF NOT EXISTS feedback (
		id TEXT PRIMARY KEY NOT NULL,
		created_at INTEGER NOT NULL,
		account_id TEXT NOT NULL DEFAULT '',
		account_scope TEXT NOT NULL DEFAULT '',
		provider TEXT NOT NULL DEFAULT '',
		category TEXT NOT NULL,
		content TEXT NOT NULL,
		contact TEXT NOT NULL DEFAULT '',
		app_version TEXT NOT NULL DEFAULT '',
		android_version TEXT NOT NULL DEFAULT '',
		device_model TEXT NOT NULL DEFAULT '',
		extra_context TEXT NOT NULL DEFAULT '',
		client_id TEXT NOT NULL DEFAULT '',
		delivery_status TEXT NOT NULL,
		delivery_error TEXT NOT NULL DEFAULT ''
	);
	CREATE INDEX IF NOT EXISTS idx_feedback_created_at ON feedback(created_at);
	CREATE UNIQUE INDEX IF NOT EXISTS idx_feedback_client_id ON feedback(account_scope, client_id) WHERE client_id <> '';`

func migrateStore(db *sql.DB) error {
	tx, err := db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()

	var version int
	if err := tx.QueryRow("PRAGMA user_version").Scan(&version); err != nil {
		return err
	}
	if version == 5 {
		return nil
	}
	if version < 0 || version > 5 {
		return fmt.Errorf("unsupported database version %d", version)
	}
	if version == 0 {
		var legacy bool
		if err := tx.QueryRow("SELECT EXISTS(SELECT 1 FROM sqlite_schema WHERE type='table' AND name='identity')").Scan(&legacy); err != nil {
			return err
		}
		tables := []string{"identity", "session", "record", "operation", "sync_clock", "vault_key"}
		if legacy {
			var hasVaultKey bool
			if err := tx.QueryRow("SELECT EXISTS(SELECT 1 FROM sqlite_schema WHERE type='table' AND name='vault_key')").Scan(&hasVaultKey); err != nil {
				return err
			}
			if !hasVaultKey {
				// Older installations only have the passphrase-protected vault record.
				if _, err := tx.Exec("CREATE TABLE vault_key (id INTEGER PRIMARY KEY, key TEXT NOT NULL)"); err != nil {
					return err
				}
			}
			for _, name := range tables {
				if _, err := tx.Exec("ALTER TABLE " + name + " RENAME TO legacy_" + name); err != nil {
					return err
				}
			}
		}
		if _, err := tx.Exec(accountSchema); err != nil {
			return err
		}
		if legacy {
			statements := []string{
				"INSERT INTO account VALUES(?)",
				"INSERT INTO identity SELECT ?, provider, subject, name, avatar FROM legacy_identity",
				"INSERT INTO session SELECT token, ?, provider, expires FROM legacy_session",
				"INSERT INTO record SELECT ?, key, revision, stamp, value FROM legacy_record",
				"INSERT INTO operation SELECT ?, id, revision FROM legacy_operation",
				"INSERT INTO sync_clock SELECT ?, revision FROM legacy_sync_clock WHERE id=1",
				"INSERT INTO vault_key SELECT ?, key FROM legacy_vault_key WHERE id=1",
			}
			for _, statement := range statements {
				if _, err := tx.Exec(statement, legacyAccountID); err != nil {
					return err
				}
			}
			for _, name := range tables {
				if _, err := tx.Exec("DROP TABLE legacy_" + name); err != nil {
					return err
				}
			}
		}
		version = 1
	}
	if version == 1 {
		if _, err := tx.Exec(feedbackSchema); err != nil {
			return err
		}
		version = 2
	}
	if version == 2 {
		hasClientID, err := tableHasColumn(tx, "feedback", "client_id")
		if err != nil {
			return err
		}
		if !hasClientID {
			if _, err := tx.Exec("ALTER TABLE feedback ADD COLUMN client_id TEXT NOT NULL DEFAULT ''"); err != nil {
				return err
			}
		}
		version = 3
	}
	if version == 3 {
		version = 4
	}
	if version == 4 {
		hasScope, err := tableHasColumn(tx, "feedback", "account_scope")
		if err != nil {
			return err
		}
		if !hasScope {
			if _, err := tx.Exec("ALTER TABLE feedback ADD COLUMN account_scope TEXT NOT NULL DEFAULT ''"); err != nil {
				return err
			}
		}
		if _, err := tx.Exec("UPDATE feedback SET account_scope = 'legacy:' || id WHERE account_scope = '' AND account_id <> ''"); err != nil {
			return err
		}
		if _, err := tx.Exec("DROP INDEX IF EXISTS idx_feedback_client_id"); err != nil {
			return err
		}
		if _, err := tx.Exec("CREATE UNIQUE INDEX IF NOT EXISTS idx_feedback_client_id ON feedback(account_scope, client_id) WHERE client_id <> ''"); err != nil {
			return err
		}
		if _, err := tx.Exec("PRAGMA user_version=5"); err != nil {
			return err
		}
	}
	return tx.Commit()
}

func tableHasColumn(tx *sql.Tx, table, column string) (bool, error) {
	rows, err := tx.Query("PRAGMA table_info(" + table + ")")
	if err != nil {
		return false, err
	}
	defer rows.Close()
	for rows.Next() {
		var cid int
		var name, colType string
		var notNull int
		var dflt sql.NullString
		var pk int
		if err := rows.Scan(&cid, &name, &colType, &notNull, &dflt, &pk); err != nil {
			return false, err
		}
		if name == column {
			return true, nil
		}
	}
	return false, rows.Err()
}
