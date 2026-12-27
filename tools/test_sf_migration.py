"""Check production migration SQL against Room's exported schemas without Android dependencies."""
import json
import re
import sqlite3
from pathlib import Path

root = Path(__file__).resolve().parents[1]
schemas = root / "app/schemas/com.novelai.assistant.data.db.NovelDatabase"
old = json.loads((schemas / "1.json").read_text(encoding="utf-8"))["database"]
new = json.loads((schemas / "2.json").read_text(encoding="utf-8"))["database"]
db = sqlite3.connect(":memory:")
for entity in old["entities"]:
    db.execute(entity["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
db.execute("INSERT INTO books VALUES ('original', '本地旧书', '作者', NULL, 'old.txt', 'LOCAL_TXT', 2, 1, 50, '收藏', 100, 200)")
db.execute("INSERT INTO chapters VALUES ('old-ch', 'original', 0, '第一章', '保留的正文', 'ORIGINAL', NULL, NULL, 1, 100)")
db.execute("INSERT INTO chapters VALUES ('failed-ch', 'original', 1, '第二章', '（本章抓取失败：未登录）', 'ORIGINAL', NULL, NULL, 0, 100)")
source = (root / "app/src/main/java/com/novelai/assistant/data/db/NovelDatabase.kt").read_text(encoding="utf-8")


def migration_sql(migration):
    body = source.split(f"val SF_MIGRATION_{migration} =", 1)[1].split("\nval ", 1)[0]
    return re.findall(r'db\.execSQL\(\s*"([^"\n]+)"\s*\)', body)


statements = migration_sql("1_2")
assert len(statements) == 5, "Review changed migration statements"
with db:
    for sql in statements:
        db.execute(sql)
expected = sqlite3.connect(":memory:")
for entity in new["entities"]:
    table = entity["tableName"]
    expected.execute(entity["createSql"].replace("${TABLE_NAME}", table))
    assert db.execute(f"PRAGMA table_info({table})").fetchall() == expected.execute(f"PRAGMA table_info({table})").fetchall(), table
assert db.execute("SELECT content,isFavorite,remoteId,downloaded FROM chapters WHERE id='old-ch'").fetchone() == ("保留的正文", 1, None, 0)
assert db.execute("SELECT currentReadingChapterIndex,readingProgressPercent,category FROM books").fetchone() == (1, 50, "收藏")
assert db.execute("SELECT content,fetchError FROM chapters WHERE id='failed-ch'").fetchone() == ("", "旧版抓取失败，请重新获取本书目录")
db.execute("INSERT INTO chapters VALUES ('cached', 'original', 2, '缓存章', '临时正文', 'ORIGINAL', NULL, NULL, 0, 100, '123', 0, 0, '')")
db.execute("INSERT INTO chapters VALUES ('pinned', 'original', 3, '下载章', '下载正文', 'ORIGINAL', NULL, NULL, 0, 100, '124', 0, 1, '')")
dao = (root / "app/src/main/java/com/novelai/assistant/data/db/Daos.kt").read_text(encoding="utf-8")
clear = re.search(r'@Query\("([^"\n]+)"\)\s+suspend fun clearReadingCache', dao).group(1)
# The chapter schema was unchanged from 2 to 9. Run the production backfill
# before exercising today's cache DAO against these migrated rows.
def chapter_schema(version):
    schema = json.loads((schemas / f"{version}.json").read_text(encoding="utf-8"))["database"]
    return next(entity for entity in schema["entities"] if entity["tableName"] == "chapters")


def kotlin_string(expression):
    return "".join(re.findall(r'"([^"]*)"', expression))


assert chapter_schema(2)["createSql"] == chapter_schema(9)["createSql"]
blank_chars = kotlin_string(dao.split("const val BLANK_CHARACTERS =", 1)[1].split("\n\n", 1)[0])
migration = source.split("val OFFLINE_COVERAGE_MIGRATION_9_10 =", 1)[1].split("\nval ", 1)[0]
for expression in re.findall(r'db\.execSQL\((.*?)\)\s*\n', migration, re.DOTALL):
    db.execute(kotlin_string(expression).replace("$BLANK_CHARACTERS", blank_chars))
expected.execute(chapter_schema(10)["createSql"].replace("${TABLE_NAME}", "expected_chapters"))
assert db.execute("PRAGMA table_info(chapters)").fetchall() == expected.execute("PRAGMA table_info(expected_chapters)").fetchall()
assert db.execute("SELECT id FROM chapters WHERE hasRemoteText=1 ORDER BY id").fetchall() == [("cached",), ("pinned",)]
db.execute(clear)
assert db.execute("SELECT id FROM chapters WHERE hasRemoteText=1").fetchall() == [("pinned",)]
assert db.execute("SELECT content FROM chapters WHERE id='cached'").fetchone()[0] == ""
assert db.execute("SELECT content FROM chapters WHERE id='pinned'").fetchone()[0] == "下载正文"
assert db.execute("SELECT content FROM chapters WHERE id='old-ch'").fetchone()[0] == "保留的正文"
print("PASS: Room 1->2 and 9->10 chapter schemas, retained book/progress/favorite, failed-text cleanup, cache clear preserves downloads and local books")

db5 = sqlite3.connect(":memory:")
schema5 = json.loads((schemas / "5.json").read_text(encoding="utf-8"))["database"]
schema6 = json.loads((schemas / "6.json").read_text(encoding="utf-8"))["database"]
book5 = next(entity for entity in schema5["entities"] if entity["tableName"] == "books")
book6 = next(entity for entity in schema6["entities"] if entity["tableName"] == "books")
db5.execute(book5["createSql"].replace("${TABLE_NAME}", "books"))
db5.execute(book6["createSql"].replace("${TABLE_NAME}", "expected"))
db5.execute("INSERT INTO books VALUES ('old', '旧书', '', NULL, '', 'LOCAL_TXT', 1, 0, 50, '默认', 100, 200, 1)")
db5.execute("INSERT INTO books VALUES ('remote', '远程', '', NULL, '', 'BOLUOBAO', 1, 0, 20, '默认', 220, 260, 0)")
for sql in migration_sql("5_6"):
    db5.execute(sql)
assert db5.execute("PRAGMA table_info(books)").fetchall() == db5.execute("PRAGMA table_info(expected)").fetchall()
assert db5.execute("SELECT title, lastReadAt, COALESCE(bookshelfAddedAt, createdAt) FROM books WHERE id='old'").fetchone() == ("旧书", 200, 100)
toggle = re.search(r'@Query\("""\s*(UPDATE books SET inBookshelf.*?)"""\)\s+suspend fun updateInBookshelf', dao, re.DOTALL).group(1)
for flag, at, recorded in [(1, 300, 300), (1, 400, 300), (0, 500, None), (1, 600, 600)]:
    db5.execute(toggle, {"bookId": "remote", "inBookshelf": flag, "addedAt": at})
    assert db5.execute("SELECT inBookshelf, bookshelfAddedAt, lastReadAt FROM books WHERE id='remote'").fetchone() == (flag, recorded, 260)
print("PASS: Room 5->6 schema, legacy fallback, and idempotent shelf timestamps")
