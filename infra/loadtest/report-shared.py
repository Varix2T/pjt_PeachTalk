from pathlib import Path
import json,hashlib
p=Path(__file__).resolve().parent; r=p/'results'
old=json.loads((p/'high-2026-11-20.json').read_text(encoding='utf-8'))
baselines=[old['baseline_50vu']]+old['measurements']
new=json.loads((r/'scale-shared-20261120-analysis.json').read_text(encoding='utf-8'))
meta=json.loads((r/'scale-shared-20261120-metadata.json').read_text(encoding='utf-8'))
assert [x['vus'] for x in new]==[50,75,100]
assert meta['before']==old['metadata']['before'] and meta['image']==old['metadata']['image']
assert all(x['unchanged'] for x in meta['stages'])
sha=hashlib.sha256((r/'scale-fixtures.json').read_bytes()).hexdigest()
assert sha==old['fixture_sha256']
def k6(x): return next(v for k,v in x['resources'].items() if 'measure' in k)
comparisons=[]; warmups=[]
for b,x in zip(baselines,new):
 assert b['vus']==x['vus'] and x['session_logins']==x['vus']
 assert x['thresholds_passed'] and x['checks']['fails']==0
 assert x['requests']==x['list_requests']+x['history_requests']
 assert len(x['resources'])==4 and all(v['samples']>120 for v in x['resources'].values())
 o=k6(b); n=k6(x)
 comparisons.append({'vus':x['vus'],'memory_peak_reduction_pct':(1-n['memory_max_mib']/o['memory_max_mib'])*100,'memory_mean_reduction_pct':(1-n['memory_mean_mib']/o['memory_mean_mib'])*100,'cpu_mean_change_pct':(n['cpu_mean_pct']/o['cpu_mean_pct']-1)*100,'rps_change_pct':(x['rps']/b['rps']-1)*100})
 m=json.loads((r/f"scale-shared-20261120-{x['vus']}vu-warmup.json").read_text(encoding='utf-8'))['metrics']
 warmups.append({'vus':x['vus'],'negative_timing_samples':m['negative_timing_samples']['values']['count'],'checks':m['checks']['values'],'http_error_rate':m['request_failed']['values']['rate']})
lines=['# k6 정답 데이터 전달 개선 — 2026-11-20','',
'브랜치 `test/S15P31C109-427-isolated-load-smoke`. 기존 [75·100 VU 보고서](high-2026-11-20.md)와 [50 VU 재확인](scale-2026-11-20.md)을 기준으로 비교한다.','',
'## 무엇을 왜 바꿨는가','',
'기존 high-session.js는 init에서 전체 fixture를 JSON.parse했고 setup에서 각 세션의 정답 전체와 토큰을 반환했다. 전체 정답 복사와 세션 수에 비례한 setup 전달 데이터가 k6 메모리를 키우는 구조였다.',
'새 shared-session.js는 SharedArray 콜백 안에서 정답 파일을 읽고, setup에서는 세션별 토큰만 반환한다. 각 VU는 첫 반복에서 자기 계정의 정답 항목 하나를 가져와 localFixture에 보관하고 이후 재사용한다. SharedArray는 setup 반환값에 넣지 않는다. 토큰 배열 전달은 여전히 남아 있어 메모리가 VU 수와 무관해지는 구조는 아니다.',
'공식 근거: [Grafana SharedArray 문서](https://grafana.com/docs/k6/latest/javascript-api/k6-data/sharedarray/). SharedArray는 VU 사이의 원본 데이터를 공유하며 항목 접근 시 해당 항목 사본을 제공한다. setup 반환 시 공유 효과가 사라지므로 반환하지 않는 구조를 적용했다.',
'메시지 내용·소유권·누락·중복·페이지 경계·최신 메시지·안 읽은 수의 검증을 제거하지 않았다. diff로 데이터 보관·접근 및 50 VU 허용 외에 조회 흐름이 동일함을 확인했다. API 애플리케이션 코드는 변경하지 않았다.','',
'## 고정한 조건','',
'50계정·150개 대화방·150,000개 메시지 및 fixture 파일 SHA-256, 메시지·대화방 해시, API 이미지 digest는 이전과 같다. VU index modulo 50으로 배정해 50 VU는 계정당 1세션, 75 VU는 25계정에 2세션, 100 VU는 계정당 2세션이다. 데이터나 계정을 추가하지 않았다.',
'각 단계: 격리 API 재시작·Redis 초기화 → readiness → 워밍업 60초 → 측정 300초. phase별 VU당 1회 로그인하고 토큰을 재사용한다. 반복당 목록 1회·내역 20개씩 3페이지·총 대기 0.8초다. DB는 단계별로 재시작하지 않았고 데이터 해시 검사도 전체 메시지를 읽으므로 cold-cache 시험이 아니다.',
'RPS는 측정 창 안에서 시작한 조회 수 / 300이다. setup 로그인·워밍업은 제외한다. p95는 95% 요청이 해당 시간 이내라는 의미이며 think time과 실제 모바일 네트워크 지연은 포함하지 않는다.','',
'## 응답시간과 처리량','',
'| VU | 방식 | RPS | 목록 평균 / p95 / p99 (ms) | 내역 평균 / p95 / p99 (ms) | HTTP 오류율 | 음수 시간 |',
'|---:|---|---:|---:|---:|---:|---:|']
for b,x in zip(baselines,new):
 for label,v in [('기존',b),('개선',x)]:
  l=v['latency_ms']['list']; h=v['latency_ms']['history']
  lines.append(f"| {v['vus']} | {label} | {v['rps']:.2f} | {l['avg']:.2f} / {l['p(95)']:.2f} / {l['p(99)']:.2f} | {h['avg']:.2f} / {h['p(95)']:.2f} / {h['p(99)']:.2f} | {v['http_error_rate']:.0%} | {v['negative_timing_samples']:.0f} |")
lines+=['','## k6 자원 비교','',
'| VU | 방식 | CPU 평균 / 샘플 최고 (%) | 메모리 평균 / 샘플 최고 (MiB) | 처음 / 마지막 메모리 (MiB) |',
'|---:|---|---:|---:|---:|']
for b,x in zip(baselines,new):
 for label,v in [('기존',b),('개선',x)]:
  z=k6(v)
  lines.append(f"| {v['vus']} | {label} | {z['cpu_mean_pct']:.2f} / {z['cpu_max_pct']:.2f} | {z['memory_mean_mib']:.2f} / {z['memory_max_mib']:.2f} | {z['memory_first_mib']:.2f} / {z['memory_last_mib']:.2f} |")
for c in comparisons:
 lines.append(f"\n- {c['vus']} VU: k6 최고 메모리 {c['memory_peak_reduction_pct']:.2f}% 감소, 평균 메모리 {c['memory_mean_reduction_pct']:.2f}% 감소, 평균 CPU {c['cpu_mean_change_pct']:+.2f}%, 처리량 {c['rps_change_pct']:+.2f}% 변화.")
lines+=['','## 서버 자원과 검증','', '| VU | 대상 | CPU 평균 / 최고 (%) | 메모리 평균 / 최고 (MiB) | 샘플 수 |','|---:|---|---:|---:|---:|']
for x in new:
 for name,z in x['resources'].items():
  if 'measure' in name: continue
  lines.append(f"| {x['vus']} | {name.split('-')[-2]} | {z['cpu_mean_pct']:.2f} / {z['cpu_max_pct']:.2f} | {z['memory_mean_mib']:.2f} / {z['memory_max_mib']:.2f} | {z['samples']} |")
lines+=['',f"본 측정 조회 합계 {sum(x['requests'] for x in new):,}건. 내용 검증 실패 {sum(x['checks']['fails'] for x in new)}건, 음수 응답시간 {sum(x['negative_timing_samples'] for x in new):.0f}건. 워밍업 음수 시간 {sum(x['negative_timing_samples'] for x in warmups):.0f}건. 전체 threshold를 통과했다. 내용 검증 카운터에는 setup·종료 유예 검증도 포함된다.",
'이전 최초 50 VU에서 발생했던 음수 duration의 원인은 미확정이다. 이번 최솟값과 횟수를 원본 그대로 보존했고 음수값을 제거하거나 보정하지 않았다.',
'자원 수치는 약 2초 간격 Docker stats 중 본 측정 창에 온전히 포함된 샘플을 집계했다. CPU 100%는 논리 코어 약 1개이며 22코어 호스트 전체 포화율이 아니다. 메모리는 컨테이너 사용량이다. 표본 최고가 순간 최대 전체를 보장하지 않는다.','',
'## 해석과 한계','',
'정답 검증과 서버 요청 흐름을 유지하면서 k6 메모리를 줄이는 것이 이번 개선 목표다. 실측 메모리 감소는 개선된 데이터 보관·전달 구조와 일치하지만 SharedArray 적용과 setup 축소 각각의 기여도는 분리하지 않았다. CPU와 응답시간은 각 1회 순차 실행 비교이며 반복 무작위 대조가 아니므로 작은 차이를 최적화 효과로 단정하지 않는다.',
'API 변경이 없으므로 응답시간 변화가 서버 코드 개선을 의미하지 않는다. 같은 호스트의 부하 생성기 비용, JVM·DB 캐시, 실행 순서 변동이 함께 작용할 수 있다. 5분 결과는 장기 메모리 안정성·누수 여부 또는 운영 최대 용량을 증명하지 않는다.',
'기존 50계정을 여러 세션이 공유하는 조건이며 실제 100계정의 분포와 다르다. AI 생성·쓰기·검색·nginx/TLS·실제 모바일 네트워크는 포함하지 않았다.',
'실행: python infra/loadtest/run-shared.py → python infra/loadtest/analyze-shared.py → python infra/loadtest/report-shared.py. 기존 결과는 보존되며 raw 로그·계정 데이터는 Git 제외 results/에 둔다. 공유 집계는 shared-2026-11-20.json이다.',
'운영 서비스 변경·dev 병합·커밋·push·Jira 변경은 하지 않았다. 변경은 같은 브랜치의 infra/loadtest/ 안에 미커밋 상태로 남는다.']
(p/'shared-2026-11-20.md').write_text('\n'.join(lines)+'\n',encoding='utf-8')
(p/'shared-2026-11-20.json').write_text(json.dumps({'baselines':baselines,'measurements':new,'comparisons':comparisons,'warmups':warmups,'metadata':meta,'fixture_sha256':sha},ensure_ascii=False,indent=2),encoding='utf-8')
print(json.dumps(comparisons,indent=2))
