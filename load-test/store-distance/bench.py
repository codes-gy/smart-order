"""
거리순 매장 검색 전후 쿼리 시간 측정(docs/adr/0013). 실제 앱 쿼리와 같은 SQL을 PostgreSQL에 직접 보낸다.
준비: Flyway로 만든 스키마(idx_store_lat_lng 포함)에 seed-10k-stores.sql을 넣은 DB.
  docker exec -i <pg 컨테이너> psql -U postgres -d <db> < load-test/store-distance/seed-10k-stores.sql
  python load-test/store-distance/bench.py   # 컨테이너 이름·DB는 아래 PG_CONTAINER / PG_DB 환경변수
각 쿼리를 EXPLAIN (ANALYZE)로 21번 돌려 첫 회를 빼고 Execution Time 중앙값을 낸다(계획 시간·네트워크 제외).
"""
import math, subprocess, re, statistics, os, sys
os.environ["MSYS_NO_PATHCONV"]="1"
R=6371000.0
DIST="""CAST(2 * 6371000.0 * ASIN(LEAST(1.0, SQRT(
 POWER(SIN(RADIANS(s.latitude - {lat}) / 2), 2)
 + COS(RADIANS({lat})) * COS(RADIANS(s.latitude)) * POWER(SIN(RADIANS(s.longitude - {lng}) / 2), 2)
))) AS DOUBLE PRECISION)"""
def psql(sql):
    return subprocess.run(["docker","exec","-i",os.environ.get("PG_CONTAINER","so4-pg"),"psql","-U","postgres","-d",os.environ.get("PG_DB","smartorder_flyway"),"-At"],input=sql,capture_output=True,text=True,encoding="utf-8").stdout
def box(lat,lng,r):
    a=r/R
    if a>=math.pi: return (-90,90,-180,180)
    d=math.degrees(a); mn,mx=lat-d,lat+d
    if mn<=-90 or mx>=90: return (max(mn,-90),min(mx,90),-180,180)
    ratio=math.sin(a)/math.cos(math.radians(lat))
    if ratio>=1: return (mn,mx,-180,180)
    dl=math.degrees(math.asin(ratio))
    if lng-dl<-180 or lng+dl>180: return (mn,mx,-180,180)
    return (mn,mx,lng-dl,lng+dl)
def old_sql(lat,lng,limit,last=None):
    w=f"WHERE t.distance > {last[0]!r} OR (t.distance = {last[0]!r} AND t.id > {last[1]})" if last else ""
    return f"SELECT t.id, t.distance FROM (SELECT s.id AS id, {DIST.format(lat=lat,lng=lng)} AS distance FROM store s) t {w} ORDER BY t.distance, t.id LIMIT {limit}"
def new_sql(lat,lng,limit,r,last=None):
    b=box(lat,lng,r); ld,li=(last if last else (-1.0,-1))
    return (f"SELECT t.id, t.distance FROM (SELECT s.id AS id, {DIST.format(lat=lat,lng=lng)} AS distance FROM store s "
            f"WHERE s.latitude BETWEEN {b[0]!r} AND {b[1]!r} AND s.longitude BETWEEN {b[2]!r} AND {b[3]!r}) t "
            f"WHERE t.distance <= {r!r} AND (t.distance > {ld!r} OR (t.distance = {ld!r} AND t.id > {li})) ORDER BY t.distance, t.id LIMIT {limit}")
def exec_ms(sql, n=21):
    out=psql("".join(f"EXPLAIN (ANALYZE) {sql};\n" for _ in range(n)))
    ts=[float(x) for x in re.findall(r"Execution Time: ([0-9.]+) ms",out)]
    return statistics.median(ts[1:]), ts  # 첫 회 제외
def rows(sql): return [l.split("|") for l in psql(sql+";").strip().splitlines() if l]
def new_search(lat,lng,limit,last=None):
    r=(last[0] if last else 0.0)+3000.0; steps=[]
    while True:
        sql=new_sql(lat,lng,limit,r,last); res=rows(sql); steps.append((r,len(res),sql))
        if len(res)>=limit or r>=20_100_000: return res,steps
        r=min(r*4,20_100_000)
LIMIT=21
cases=[("강남역(밀집)",37.4979,127.0276,None),("대구(중간)",35.8714,128.6014,None),("울릉도 부근(희소)",37.4844,130.9057,None)]
# 5페이지째(80행 뒤) 커서
r80=rows(old_sql(37.4979,127.0276,80))[-1]; cases.append(("강남역 5페이지(80행 뒤)",37.4979,127.0276,(float(r80[1]),int(r80[0]))))
for name,lat,lng,last in cases:
    o=rows(old_sql(lat,lng,LIMIT,last)); res,steps=new_search(lat,lng,LIMIT,last)
    same=[x[0] for x in o]==[x[0] for x in res]
    om,_=exec_ms(old_sql(lat,lng,LIMIT,last))
    nm=sum(exec_ms(s[2])[0] for s in steps)
    print(f"{name}: 결과 동일={same} | 전: {om:.3f} ms | 후: {nm:.3f} ms (쿼리 {len(steps)}번, 반경 {[int(s[0]) for s in steps]} m, 행수 {[s[1] for s in steps]})")
print("---- EXPLAIN 전(강남역 첫 페이지)"); print(psql(f"EXPLAIN (ANALYZE, BUFFERS) {old_sql(37.4979,127.0276,LIMIT)};"))
print("---- EXPLAIN 후(강남역 첫 페이지, 반경 3km)"); print(psql(f"EXPLAIN (ANALYZE, BUFFERS) {new_sql(37.4979,127.0276,LIMIT,3000.0)};"))
