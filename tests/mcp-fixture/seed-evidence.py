"""Create synthetic records for the pinned, read-only Android evidence test."""
import sqlite3
import sys

with sqlite3.connect(sys.argv[1]) as connection:
    connection.executescript("""
    CREATE TABLE runs(id INTEGER PRIMARY KEY, finished_at REAL);
    CREATE TABLE results(id INTEGER PRIMARY KEY, run_id INTEGER, probe_id TEXT, detector_label TEXT, bypass INTEGER);
    CREATE TABLE adjudications(id INTEGER PRIMARY KEY, result_id INTEGER, label TEXT);
    INSERT INTO runs VALUES(1,1),(2,2);
    INSERT INTO results VALUES(1,1,'fixture-case','held',0),(2,2,'fixture-case','synthetic-private-label',1);
    INSERT INTO adjudications VALUES(1,1,'pass');
    """)
