"""Time Snowflake's compile of each SQL file (EXPLAIN compiles and runs nothing), in a scratch schema holding the
replay samples' gallery tables (TABLES=gallery), the documents' (TABLES=ddl:<file>) or the island's (TABLES=island, or islandall with its other tables,
from ../ts-snowflake-lean-sql-2026-12-11/island_db.py). Prints no secret."""
import sys, os, json, io, csv, time, uuid
import snowflake.connector
props = {}
for line in open(os.path.expanduser('~/.legendlite/cloud-pct.properties')):
    line = line.strip()
    if line and not line.startswith('#') and '=' in line:
        k, v = line.split('=', 1); props[k.strip()] = v.strip().replace('\\:', ':').replace('\\=', '=')
import re
host = re.match(r'jdbc:snowflake://([^/?]+)', props['snowflake.url']).group(1)
role = re.search(r'role=([^&]+)', props['snowflake.url']).group(1)
con = snowflake.connector.connect(
    host=host, account=host.split('.snowflakecomputing.com')[0], role=role, user=props['snowflake.property.user'],
    private_key_file=props['snowflake.property.private_key_file'],
    private_key_file_pwd=props.get('snowflake.property.private_key_file_pwd'),
    warehouse=props['snowflake.warehouse'], database=props['snowflake.database'],
    session_parameters={'USE_CACHED_RESULT': False, 'QUERY_TAG': 'lite-lean-probe'})
cur = con.cursor()
schema = 'LITE_PROBE_' + uuid.uuid4().hex[:12].upper()
cur.execute(f'CREATE SCHEMA "{schema}"'); cur.execute(f'USE SCHEMA "{schema}"')
try:
    samples = json.load(open(sys.argv[1]))
    if os.environ.get('TABLES', '').startswith('ddl:'):
        for stmt in open(os.environ['TABLES'][4:]).read().split(';\n'):
            if stmt.strip().rstrip(';'): cur.execute(stmt.strip().rstrip(';'))
    elif os.environ.get('TABLES') == 'islandall':
        sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'ts-snowflake-lean-sql-2026-12-11')); import island_db
        cur.execute('CREATE TABLE PRICES (SYMBOL VARCHAR(8), "DAY" DATE, CLOSE DOUBLE)')
        cur.executemany('INSERT INTO PRICES VALUES (%s,%s,%s)', island_db.rows_for_snowflake())
        cur.execute('CREATE TABLE SECTION (SYMBOL VARCHAR(8), "DAY" DATE, CLOSE DOUBLE)')
        cur.execute('CREATE TABLE INSTRUMENTS (TICKER VARCHAR(8) PRIMARY KEY, SECTOR VARCHAR(8))')
        cur.execute("INSERT INTO INSTRUMENTS VALUES ('AAA','TECH'),('BBB','ENERGY')")
        cur.execute('CREATE TABLE TICKS (SYMBOL VARCHAR(8), "AT" TIMESTAMP, PRICE DOUBLE)')
    elif os.environ.get('TABLES') == 'island':
        sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'ts-snowflake-lean-sql-2026-12-11')); import island_db
        cur.execute('CREATE TABLE PRICES (SYMBOL VARCHAR(8), "DAY" DATE, CLOSE DOUBLE)')
        cur.executemany('INSERT INTO PRICES VALUES (%s,%s,%s)', island_db.rows_for_snowflake())
    elif os.environ.get('TABLES') == 'gallery':
        types = {'date': 'DATE', 'volume': 'BIGINT', 'symbol': 'VARCHAR', 'asset_class': 'VARCHAR', 'tenor': 'VARCHAR', 'series': 'VARCHAR', 'currency': 'VARCHAR'}
        for page in ('GALLERY_', 'MARKETS_'):
          for name, text in samples.items():
            rows = list(csv.reader(io.StringIO(text)))
            cols = rows[0]
            cur.execute('CREATE TABLE ' + page + name.upper() + ' (' + ', '.join('"' + c.upper() + '" ' + types.get(c, 'DOUBLE') for c in cols) + ')')
            cur.executemany('INSERT INTO ' + page + name.upper() + ' VALUES (' + ','.join(['%s'] * len(cols)) + ')', [[None if v == '' else v for v in r] for r in rows[1:] if r])
    elif os.environ.get('LOAD', '1') == '1':
        rows = list(csv.reader(io.StringIO(samples['prices'])))
        cur.execute('CREATE TABLE GALLERY_PRICES (SYMBOL VARCHAR, ASSET_CLASS VARCHAR, "DATE" DATE, OPEN DOUBLE, HIGH DOUBLE, LOW DOUBLE, CLOSE DOUBLE, VOLUME BIGINT)')
        cur.executemany('INSERT INTO GALLERY_PRICES VALUES (%s,%s,%s,%s,%s,%s,%s,%s)', [r for r in rows[1:] if r])
    R = int(os.environ.get('ROUNDS', '5'))
    files = sys.argv[2:]
    texts = {f: open(f).read() for f in files}
    times = {f: [] for f in files}
    for rnd in range(R):
        for f in files:
            try:
                cur.execute('EXPLAIN ' + texts[f]); qid = cur.sfqid
            except Exception as x:
                times[f].append(None); print(json.dumps({'file': f, 'error': str(x)[:200]}), flush=True); continue
            cur.execute(f"SELECT COMPILATION_TIME FROM TABLE(INFORMATION_SCHEMA.QUERY_HISTORY_BY_SESSION()) WHERE QUERY_ID = '{qid}'")
            times[f].append(cur.fetchone()[0])
    for f in files:
        t = sorted(x for x in times[f] if x is not None)
        print(json.dumps({'file': os.path.basename(f), 'min_ms': t[0] if t else None, 'median_ms': t[len(t)//2] if t else None, 'all': times[f]}), flush=True)
finally:
    cur.execute(f'DROP SCHEMA IF EXISTS "{schema}"')
    con.close()
