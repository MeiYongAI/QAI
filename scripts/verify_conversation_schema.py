"""Validate production SQLite statements with SQLite, independently of Android stubs.
This exercises SQL contracts; QQ hooks and Android SQLiteOpenHelper still need device validation.
"""
import json
import re
import sqlite3
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / 'app/src/main/java/io/github/meiyongai/qai'
SCHEMA = (BASE / 'data/memory/SessionMemoryManager.kt').read_text(encoding='utf-8')
STORE = (BASE / 'data/conversation/ConversationStore.kt').read_text(encoding='utf-8')

def literals(source):
    return [json.loads(match.group()) for match in re.finditer(r'"(?:[^"\\]|\\.)*"', source)]

DDL = [value for value in literals(SCHEMA) if value.startswith(('CREATE TABLE ', 'CREATE INDEX '))]

def statement(prefix):
    return next(value for value in literals(STORE) if value.startswith(prefix))

class ConversationSqlContract(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(':memory:')
        self.db.execute('PRAGMA foreign_keys=ON')
        for sql in DDL:
            self.db.execute(sql)

    def tearDown(self):
        self.db.close()

    def session(self, key='a'):
        self.db.execute(statement('INSERT OR IGNORE INTO qai_conversations(id,title,type'), (key, 'chat', 'GROUP', 1000))

    def message(self, key, msg_id, time, seq, flags=0, text='message'):
        self.db.execute('INSERT INTO qai_messages(session_id,msg_id,seq,time,sender_id,text,payload,flags) VALUES(?,?,?,?,?,?,?,?)',
                        (key, msg_id, seq, time, 'uid', text, '{}', flags))

    def test_v1_and_v2_migrations_preserve_existing_memory(self):
        for version in (1, 2):
            with sqlite3.connect(':memory:') as db:
                legacy = [s for s in DDL if 'session_memory(' in s]
                current = [s for s in DDL if any(t in s for t in ('qai_sessions(', 'qai_turns(', 'qai_turn_session '))]
                new = [s for s in DDL if s not in legacy + current]
                for sql in legacy + (current if version == 2 else []):
                    db.execute(sql)
                db.execute("INSERT INTO session_memory VALUES('old','legacy','GROUP','keep','[]',1)")
                if version == 2:
                    db.execute("INSERT INTO qai_sessions VALUES('owned','title','GROUP','revision','summary',2)")
                    db.execute("INSERT INTO qai_turns(session_id,prompt,reply,created_at) VALUES('owned','question','reply',2)")
                for sql in (current if version == 1 else []) + new:
                    db.execute(sql)
                self.assertEqual('keep', db.execute('SELECT summary FROM session_memory').fetchone()[0])
                if version == 2:
                    self.assertEqual(('summary', 'reply'), db.execute('SELECT s.summary,t.reply FROM qai_sessions s JOIN qai_turns t ON s.id=t.session_id').fetchone())
                self.assertEqual([], db.execute('PRAGMA foreign_key_check').fetchall())

    def test_window_is_account_scoped_ordered_and_excludes_future_and_flags(self):
        self.session('a'); self.session('b')
        for values in [('a',1,90,1,0), ('a',2,95,2,1), ('a',3,99,3,0), ('a',4,101,4,0), ('b',1,99,9,0)]:
            self.message(*values)
        before = statement('m.session_id=?')
        sql = 'SELECT m.* FROM qai_messages m WHERE ' + before + ' ORDER BY m.time DESC,m.seq DESC,m.msg_id DESC LIMIT ?'
        rows = self.db.execute(sql, ('a',10,1,100,100,10,5)).fetchall()
        self.assertEqual([3,1], [row[1] for row in rows])

    def test_term_retrieval_can_find_old_related_message(self):
        self.session()
        self.message('a',1,10,1,text='older relevant')
        self.message('a',2,90,2,text='new unrelated')
        self.db.execute("INSERT INTO qai_message_terms VALUES('a',1,'费用')")
        before=statement('m.session_id=?')
        sql=('SELECT m.msg_id FROM qai_messages m JOIN qai_message_terms t ON m.session_id=t.session_id AND m.msg_id=t.msg_id WHERE '+before+
            ' AND t.term IN (?) GROUP BY m.session_id,m.msg_id ORDER BY COUNT(*) DESC,m.time DESC,m.seq DESC LIMIT ?')
        self.assertEqual([(1,)], self.db.execute(sql, ('a',10,0,100,100,10,'费用',5)).fetchall())

    def test_recall_before_original_creates_tombstone(self):
        self.session()
        self.db.execute(statement('INSERT OR IGNORE INTO qai_messages VALUES'), ('a',1))
        self.assertEqual((1,'',''), self.db.execute('SELECT recalled,text,payload FROM qai_messages').fetchone())
        self.assertEqual([], self.db.execute('SELECT * FROM qai_messages WHERE session_id=? AND recalled=0',('a',)).fetchall())

    def test_state_compare_and_set_rejects_stale_revision(self):
        self.session()
        save=statement('INSERT OR REPLACE INTO qai_context_state SELECT')
        self.db.execute(save, (10,'first','a',0))
        self.db.execute('UPDATE qai_conversations SET revision=1 WHERE id=?',('a',))
        self.db.execute(save, (11,'stale','a',0))
        self.assertEqual('first',self.db.execute('SELECT state FROM qai_context_state').fetchone()[0])
        self.db.execute(save, (11,'current','a',1))
        self.assertEqual('current',self.db.execute('SELECT state FROM qai_context_state').fetchone()[0])

    def test_delete_cascades_all_chat_evidence_without_other_account(self):
        self.session('a'); self.session('b')
        self.message('a',1,1,1); self.message('b',1,1,1)
        self.db.execute("INSERT INTO qai_message_terms VALUES('a',1,'term')")
        self.db.execute("INSERT INTO qai_media VALUES('a','image','/private/image')")
        self.db.execute("INSERT INTO qai_captions VALUES('a','image','model','caption')")
        self.db.execute("INSERT INTO qai_context_state VALUES('a',0,1,'{}')")
        self.db.execute("INSERT INTO qai_forward_records VALUES('a',1,1,'[]')")
        self.db.execute('DELETE FROM qai_conversations WHERE id=?', ('a',))
        for table in ('qai_message_terms','qai_media','qai_captions','qai_context_state','qai_forward_records'):
            self.assertEqual(0,self.db.execute('SELECT COUNT(*) FROM '+table).fetchone()[0])
        self.assertEqual([('b',)],self.db.execute('SELECT session_id FROM qai_messages').fetchall())
        self.assertEqual([],self.db.execute('PRAGMA foreign_key_check').fetchall())

if __name__ == '__main__':
    unittest.main(verbosity=2)
