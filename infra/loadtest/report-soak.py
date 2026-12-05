"""Render validated aggregate results; raw credentials stay in ignored results/."""
from pathlib import Path
import json,hashlib
P=Path(__file__).resolve().parent; R=P/'results'
a=json.loads((R/'soak-20261120-analysis.json').read_text(encoding='utf-8'))
meta=json.loads((R/'soak-20261120-metadata.json').read_text(encoding='utf-8'))
prev=json.loads((P/'shared-2026-11-20.json').read_text(encoding='utf-8'))
b=next(x for x in prev['measurements'] if x['vus']==100)
assert meta['unchanged'] and meta['before']==prev['metadata']['before'] and meta['image']==prev['metadata']['image']
sha=hashlib.sha256((R/'scale-fixtures.json').read_bytes()).hexdigest(); assert sha==prev['fixture_sha256']
assert len(a['buckets'])==6 and len(a['resources'])==4
smoke=json.loads((R/'soak-20261120-1vu-smoke.json').read_text(encoding='utf-8'))['metrics']
warm=json.loads((R/'soak-20261120-100vu-warmup.json').read_text(encoding='utf-8'))['metrics']
def k6(resources): return next(v for k,v in resources.items() if 'measure' in k)
first=a['buckets'][0]; last=a['buckets'][-1]
change={'rps_first_to_last_pct':(last['rps']/first['rps']-1)*100,'k6_memory_first_bucket_mean_mib':k6(first['resources'])['memory_mean_mib'],'k6_memory_last_bucket_mean_mib':k6(last['resources'])['memory_mean_mib']}
date=a['start_kst'][:10]
lines=[f'# 100 VU·30분 유지 및 토큰 재발급 — {date}','',
'브랜치: test/S15P31C109-427-isolated-load-smoke. 운영 변경·dev 병합 없이 기존 격리 프로젝트에서 실행했다.',
f"실제 본 측정 시작: {a['start_kst']}. 원시 파일의 soak-20261120는 실행 식별자이며 실제 날짜가 아니다.",'',
'## 목적과 준비','',
'판정: 조회·재발급 기능 기준은 통과했으나 계측 품질에는 경고가 있다. 15~20분 내역 조회에서 음수 duration 1건(-28.742807ms)이 재발했다. custom history_ms와 내장 http_req_duration의 최솟값이 같아 custom 집계만의 문제는 아니다. 원시 요청별 timing 상세를 저장하지 않아 원인은 미확정이다. 해당 표본을 삭제·보정하지 않았으며 지연 수치는 계측 이상을 포함한 관측값이다.',
'이전 시험은 100 VU·5분이었다. 이번에는 같은 부하를 30분 유지해 시간 경과에 따른 지연·오류·처리량·자원 사용 추이를 살피고, Access Token 만료가 다가올 때 세션을 유지하는지 검증했다.',
'50계정·150방·150,000메시지, 정답 fixture SHA-256, API 이미지와 데이터 해시를 이전과 대조했다. 계정당 2개 VU가 각각 독립 토큰을 갖는다. SharedArray와 VU별 정답 1개 보관 구조를 유지했다. 데이터 추가·변경은 없다.',
'단계: 1 VU·10초 재발급 스모크 → 격리 API 재시작·Redis 초기화 → 100 VU 워밍업 60초 → 100 VU 측정 1800초. 각 phase는 사용자별 1회 로그인하며 본 측정 창에서 로그인은 제외한다.',
'조회 반복은 목록 1회·최신 내역 20개씩 3페이지·총 대기 0.8초다. 기존 메시지 내용·소유권·최신 메시지·안 읽은 수·페이지 누락/중복 검증을 유지했다.',
'재발급은 POST /api/auth/reissue에 해당 세션의 Refresh Token을 보내는 방식이다. JWT exp 60초 전에 재발급해 새 Access Token의 사용자·30분 유효기간, Refresh Token 교체를 검사한다. 이후 조회도 같은 정답으로 검증한다. 만료 전 갱신 시험이며 만료 후 401 복구는 검증하지 않았다. 서버 TTL·인증 코드는 변경하지 않았다.',
f"1 VU 스모크는 2초 후 조기 갱신: 재발급 {smoke['refresh_requests']['values']['count']}회, 검사 실패 {smoke['checks']['values']['fails']}건. 본 시험의 자연스러운 29분 부근 갱신과 구분한다.",'',
'## 전체 결과','',
f"조회 {a['requests']:,}건, {a['rps']:.2f} RPS, HTTP 오류율 {a['error_rate']:.4%}, 음수 응답시간 {a['negative']:.0f}건. 내용 검증 실패 {a['checks']['fails']}건. 전체 threshold 통과: {a['thresholds_passed']}.",
f"재발급 {a['refresh']['count']:.0f}회, HTTP 오류율 {a['refresh']['error_rate']:.4%}, 음수 응답시간 {a['refresh']['negative']:.0f}건. 조회 지표와 재발급 지표는 분리했다.",'',
'| 경로 | 평균 ms | p95 ms | p99 ms | 최고 ms |','|---|---:|---:|---:|---:|']
for label,z in list(a['latency_ms'].items())+[('refresh',a['refresh']['latency_ms'])]:
 lines.append(f"| {label} | {z['avg']:.2f} | {z['p(95)']:.2f} | {z['p(99)']:.2f} | {z['max']:.2f} |")
lines+=['','## 5분 구간별 조회·재발급','',
'| 구간(분) | 조회 수 | RPS | 목록 p95 ms | 내역 p95 ms | 조회 오류율 | 음수 시간 | 재발급 수 |','|---|---:|---:|---:|---:|---:|---:|---:|']
for x in a['buckets']:
 lines.append(f"| {x['minutes'][0]}–{x['minutes'][1]} | {x['requests']:,} | {x['rps']:.2f} | {x['latency_ms']['list']['p(95)']:.2f} | {x['latency_ms']['history']['p(95)']:.2f} | {x['error_rate']:.4%} | {x['negative']:.0f} | {x['refresh_count']:.0f} |")
lines+=['','## 자원 추이','',
'| 구간(분) | 대상 | CPU 평균 / 최고 (%) | 메모리 평균 / 최고 (MiB) | 처음 / 마지막 메모리 (MiB) | 샘플 수 |','|---|---|---:|---:|---:|---:|']
for x in a['buckets']:
 for name,z in x['resources'].items():
  label='k6' if 'measure' in name else name.split('-')[-2]
  lines.append(f"| {x['minutes'][0]}–{x['minutes'][1]} | {label} | {z['cpu_mean_pct']:.2f} / {z['cpu_max_pct']:.2f} | {z['memory_mean_mib']:.2f} / {z['memory_max_mib']:.2f} | {z['memory_first_mib']:.2f} / {z['memory_last_mib']:.2f} | {z['samples']} |")
lines+=['','Docker stats 약 2초 간격으로 수집했고 해당 구간 안에 온전히 포함된 표본을 집계했다. CPU 100%는 논리 코어 약 1개이며 호스트 전체 포화율이 아니다. 메모리는 컨테이너 사용량이다. 표본 최고는 순간 피크 전체를 보장하지 않는다.','',
'## 이전 5분 시험과 비교','',
f"이전: {b['rps']:.2f} RPS, 목록/내역 p95 {b['latency_ms']['list']['p(95)']:.2f}/{b['latency_ms']['history']['p(95)']:.2f}ms, k6 최고 메모리 {k6(b['resources'])['memory_max_mib']:.2f}MiB.",
f"이번: {a['rps']:.2f} RPS, 목록/내역 p95 {a['latency_ms']['list']['p(95)']:.2f}/{a['latency_ms']['history']['p(95)']:.2f}ms, k6 최고 메모리 {k6(a['resources'])['memory_max_mib']:.2f}MiB.",
f"이번 첫 5분 대비 마지막 5분 처리량 변화 {change['rps_first_to_last_pct']:+.2f}%. k6 구간 평균 메모리 {change['k6_memory_first_bucket_mean_mib']:.2f}→{change['k6_memory_last_bucket_mean_mib']:.2f}MiB.",
'이번에는 측정 시간이 6배이고 5분 구간 Trend 등 계측도 추가됐다. 재발급 상태 보관도 추가했으며 실행 날짜가 다르다. 메모리 차이를 애플리케이션 누수나 정답 공유 구조의 회귀로 단정하지 않는다. 시간 추세는 위 표를 기준으로 판단하며 원인 분리는 heap/GC 등 추가 관측이 필요하다.',
'조회 오류율은 200이 아닌 조회 응답의 비율이다. RPS는 본 측정 창에서 시작한 조회 수/1800이며 setup·워밍업·재발급을 제외한다. p95는 95% 요청이 해당 시간 이내라는 뜻이다. 대기·실제 모바일 네트워크를 포함하지 않는 HTTP duration이다.','',
'## 범위와 한계','',
'관측 해석: 첫/마지막 5분 RPS는 484.28/483.95로 차이가 -0.07%다. 구간 p95는 등락했고 단조 악화하지 않았다. API 메모리는 처음/마지막 샘플 838.5/847.2MiB, DB 473.9/470.7MiB였지만 k6는 152.9/325.0MiB로 증가했다. k6 평균은 구간마다 증가해 30분 안에 평탄해졌다고 볼 수 없다. 기능 안정성과 부하 생성기의 메모리 안정성은 구분한다.',
'k6 1.4.2의 [TrendSink 소스](https://github.com/grafana/k6/blob/v1.4.2/metrics/sink.go)는 표본을 values 배열에 계속 append한다. 따라서 정답 공유 구조와 별개로 표본 누적에 따른 계측 메모리 증가가 가능한 구조다. 이번에는 전체·5분 구간별 Trend를 함께 기록했다. 이 구조는 확인했지만 실제 증가분 중 기여도는 heap 프로파일링으로 분리하지 않았다.',
'한 번의 30분 로컬 시험이며 SLO 기반 인증이나 장시간 누수 없음의 증명은 아니다. 100 VU는 50계정의 두 세션씩이다. AI 생성·쓰기·검색·nginx/TLS·실제 모바일 통신은 포함하지 않는다. API/DB/k6는 같은 호스트를 공유한다.',
'자동 125·150 VU 확대는 수행하지 않았다. 후속 확대 전에 허용 p95·오류율과 자원 한도 등 SLO를 정해야 한다. 원시 계정·토큰을 보고서에 포함하지 않았다.',
'실행/집계: run-soak.py → analyze-soak.py → report-soak.py. 원시 파일은 Git 제외 results/에 보존한다. 같은 브랜치의 infra/loadtest/만 변경했으며 커밋·push·Jira 변경·운영 변경·dev 병합은 하지 않았다.']
(P/f'soak-{date}.md').write_text('\n'.join(lines)+'\n',encoding='utf-8')
(P/f'soak-{date}.json').write_text(json.dumps({'measurement':a,'metadata':meta,'comparison':change,'fixture_sha256':sha,'baseline_100vu':b},indent=2),encoding='utf-8')
print(json.dumps({'report':f'soak-{date}.md','requests':a['requests'],'refresh':a['refresh'],'comparison':change},indent=2))
