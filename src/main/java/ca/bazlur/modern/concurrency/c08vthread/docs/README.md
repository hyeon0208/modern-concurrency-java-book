# Spring Boot 가상 스레드 자동 구성 학습 노트

Spring Boot 3.3.5 + Java 21+ 환경에서 `spring.threads.virtual.enabled=true` 한 줄이
어떻게 작동하는지를, 실제 소스 코드를 따라가며 정리한 문서들입니다.

## 읽는 순서

| # | 문서 | 답하는 질문 |
|---|---|---|
| 01 | [자동 구성 흐름](01-autoconfig-flow.md) | `enabled=true` 한 줄로 어떻게 가상 스레드 빈이 등록되는가? |
| 02 | [자동 구성 끄기](02-disabling-autoconfig.md) | 사용자 `Executor` 빈을 등록하면 왜 자동 구성이 꺼지는가? |
| 03 | [가상 스레드 적용 범위](03-scope-of-virtual-threads.md) | 자동 구성이 꺼져도 톰캣/스케줄러는 왜 가상 스레드를 쓰는가? |
| 04 | [Async vs Scheduler](04-async-vs-scheduler.md) | `@Scheduled`도 `@Async`처럼 Executor를 바꿀 수 있는가? |

## 함께 보기

- [test.md](../test.md) — 위 개념을 직접 체험하기 위한 5단계 실습 가이드
- 검증 코드: `c08vthread.controller.VirtualThreadCheckController`

## 핵심 한 줄 요약

> Spring Boot 자동 구성은 **"같은 빈 이름에 두 개의 `@Bean` 메서드를 두고
> 컨디션으로 정확히 하나만 살린다"** 는 패턴이 핵심이다.
> 가상 스레드 분기는 그 패턴이 적용된 가장 깔끔한 사례다.

## 사용한 Spring Boot 버전

이 문서들은 **Spring Boot 3.3.5** 소스 코드를 직접 인용했습니다.
3.4 이후에는 `OnExecutorCondition`이 추가되며 일부 클래스 구조가 변했지만,
근본 메커니즘(컨디션 기반 분기)은 동일합니다.
