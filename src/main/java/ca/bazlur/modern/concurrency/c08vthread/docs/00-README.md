# Spring Boot 가상 스레드 자동 구성 — 학습 가이드

이 폴더는 "Spring Boot에서 가상 스레드를 어떻게 활성화하는지, 그리고 자동 구성과 사용자 정의 빈이 어떻게 상호작용하는지"를 정리한 문서입니다.

## 출발점이 되는 질문 3가지

1. `spring.threads.virtual.enabled=true` 한 줄과 `@Bean` 으로 만든 익스큐터, 이 둘은 뭐가 다른가?
2. 두 가지를 동시에 켜놨는데 왜 빈 충돌이 안 나는가?
3. 풀 기반 익스큐터 빈 하나를 추가했더니 가상 스레드가 적용 안 됐다. 왜?

이 세 질문이 결국 같은 메커니즘 — **자동 구성의 양보 정책 + 타입 기반 매칭** — 으로 귀결됩니다.

## 학습 순서

| 순서 | 문서 | 다루는 내용 |
|---|---|---|
| 1 | [01-virtual-thread-3-ways.md](./01-virtual-thread-3-ways.md) | 가상 스레드를 켜는 3가지 방법과 적용 범위 |
| 2 | [02-auto-config-vs-user-bean.md](./02-auto-config-vs-user-bean.md) | 자동 구성이 사용자 빈에게 양보하는 메커니즘 |
| 3 | [03-bean-matching-rules.md](./03-bean-matching-rules.md) | 타입 매칭의 함정 — 빈 한 개가 영역 전체를 바꾼다 |
| 4 | [04-bean-naming.md](./04-bean-naming.md) | `applicationTaskExecutor` 이름의 진실 |
| 5 | [05-bean-lifecycle.md](./05-bean-lifecycle.md) | 빈 등록 → 양보 → 인스턴스화 → 탐색 라이프사이클 |
| 6 | [06-task-executor-adapter.md](./06-task-executor-adapter.md) | `TaskExecutorAdapter` 의 역할 |

## 핵심 한 줄 요약

> **"이름은 고정, 타입은 가변. 자동 구성은 사용자 빈에게 양보한다.
>  단, 사용자 빈 하나가 영역 전체의 자동 구성을 비활성화시킬 수도 있다."**

## 관련 코드

- `c07/spring/configuration/VirtualThreadConfig.java` — 가상 스레드 익스큐터 빈
- `c07/spring/configuration/ThreadPoolConfig.java` — 풀 기반 익스큐터 빈 (대조군)
- `c07/spring/configuration/TomcatConfig.java` — Tomcat 워커 익스큐터 교체
- `src/main/resources/application.yml` — `spring.threads.virtual.enabled=true`