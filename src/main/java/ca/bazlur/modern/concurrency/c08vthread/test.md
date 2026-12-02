# 자동 구성 흐름 체험 학습 가이드

> Spring Boot 3.3.5의 `TaskExecutionAutoConfiguration`이 어떻게 켜지고 꺼지는지를
> 단계별로 직접 확인하기 위한 실험 절차.

목표: **결과를 보는 게 아니라, 컨디션이 어떻게 평가되는지를 직접 보는 것**.
모든 단계에서 부트의 `Conditions Evaluation Report`를 같이 봅니다.
`/vt-check` 결과는 거기서 내린 결론을 **검증**하는 도구입니다.

---

## 0단계 — 사전 준비 (한 번만 설정)

### 0-1. 로그 보기

IntelliJ Run Configuration의 **VM options**에 추가:

```
-Ddebug=true
```

이걸 켜면 부트 시작 로그에 `Conditions Evaluation Report`가 찍힙니다. 가장 중요한 학습 도구입니다.

### 0-2. 두 화면 준비

- 화면 1: IntelliJ 콘솔(부트 로그 보기)
- 화면 2: 터미널에서 `curl -s localhost:8080/vt-check | jq` 실행

### 0-3. 단계마다 같은 절차

1. **Active profiles 변경 후 재시작**
2. 콘솔에서 `Conditions Evaluation Report` 검색 (Cmd+F → "TaskExecutorConfiguration")
3. `curl /vt-check` 결과와 대조
4. **로그가 말하는 것**과 **JSON이 말하는 것**이 일치하는지 확인

### 0-4. 현재 코드의 프로파일 분기

| `@Profile` | 위치 | 등록되는 빈 |
|---|---|---|
| `virtual` | `c07.spring.configuration.VirtualThreadConfig` | `applicationTaskExecutor` (가상 스레드) |
| `pool` | `c07.spring.configuration.ThreadPoolConfig` | `applicationTaskExecutor` (플랫폼 풀) |
| `custom` | `c08vthread.configuration.CustomExecutorConfig` | `customPlatformExecutor` (플랫폼) |
| (없음) | — | 사용자 빈 모두 비활성 |

`application.yml`의 `spring.threads.virtual.enabled: true`는 active profile과 무관하게 항상 켜져 있습니다.

---

## 1단계 — 자동 구성이 어떻게 켜지는지 본다

### Active profiles

```
(비워둠)
```

### 가설

- `Executor` 타입 빈이 컨테이너에 없음
- 따라서 `@ConditionalOnMissingBean(Executor.class)` 통과
- `Threading.VIRTUAL.isActive()` = true (yml에 enabled, JDK 21+)
- → `applicationTaskExecutorVirtualThreads()` 메서드만 등록됨

### 로그에서 찾을 것

콘솔에서 검색: `TaskExecutorConfiguration`

```
Positive matches:
-----------------
   TaskExecutorConfiguration matched:
      - @ConditionalOnMissingBean (types: java.util.concurrent.Executor;
        SearchStrategy: all) did not find any beans (OnBeanCondition)

   TaskExecutorConfiguration#applicationTaskExecutorVirtualThreads matched:
      - @ConditionalOnThreading (VIRTUAL) found VIRTUAL (OnThreadingCondition)

   TaskExecutorConfiguration#applicationTaskExecutor:
      Did not match:
         - @ConditionalOnThreading (PLATFORM) did not find PLATFORM (OnThreadingCondition)
```

> 여기서 직접 본 것: **두 메서드 중 하나만 살아남는 분기**가 작동했음.
> `Threading.VIRTUAL`이 활성화되어 가상 쪽이 선택됐음.

### `/vt-check` 결과로 검증

```json
{
  "hasApplicationTaskExecutorBean": true,
  "asyncResult": { "isVirtual": true },
  "http":        { "isVirtual": true }
}
```

### 무엇을 배웠나

- `@ConditionalOnMissingBean(Executor.class)`는 "없을 때 통과"
- `@ConditionalOnThreading`은 enum 분기로 둘 중 하나만 통과
- 두 컨디션이 **순차적으로** 평가됨 (클래스 → 메서드)

---

## 2단계 — 자동 구성이 어떻게 꺼지는지 본다 (핵심)

### Active profiles

```
custom
```

### 변경되는 한 가지

`CustomExecutorConfig`가 활성화되어 `customPlatformExecutor`라는 이름의 `Executor` 빈 1개가 등록됨.

### 가설

- `Executor` 빈이 컨테이너에 1개 발견됨
- `@ConditionalOnMissingBean(Executor.class)` **실패**
- `TaskExecutorConfiguration` **클래스 통째로** 비활성
- 클래스 안의 두 `@Bean` 메서드는 **컨디션 평가조차 받지 않음**
- `@Async`는 `applicationTaskExecutor`/`taskExecutor` 못 찾음 → 자체 fallback `SimpleAsyncTaskExecutor` 생성

### 로그에서 찾을 것

```
Negative matches:
-----------------
   TaskExecutorConfiguration:
      Did not match:
         - @ConditionalOnMissingBean (types: java.util.concurrent.Executor;
           SearchStrategy: all) found beans of type 'java.util.concurrent.Executor'
           customPlatformExecutor (OnBeanCondition)
```

> **이 한 줄이 학습의 하이라이트**입니다. `OnBeanCondition`이 `customPlatformExecutor`라는 빈 이름까지 명시해줍니다. 1단계의 "did not find any beans"와 정확히 반대.

또한 1단계와 달리 `applicationTaskExecutorVirtualThreads`/`applicationTaskExecutor` 메서드는 negative matches에 **나타나지도 않습니다**. 클래스가 막혔으니 메서드 평가까지 가지 않은 증거입니다.

### `/vt-check` 결과로 검증

```json
{
  "hasApplicationTaskExecutorBean": false,
  "asyncResult": {
    "isVirtual": false,
    "name": "SimpleAsyncTaskExecutor-1"
  },
  "customExecutor": {
    "isVirtual": false,
    "name": "custom-platform--1"
  },
  "http": { "isVirtual": true }
}
```

### 무엇을 배웠나

- 클래스 레벨 `@ConditionalOnMissingBean`은 "한 마리라도 발견되면" 클래스 통째로 OFF
- 클래스가 OFF되면 그 안의 `@Bean` 메서드는 평가도 안 됨 (negative matches에 안 나옴)
- 자동 구성이 꺼져도 톰캣 워커 가상 스레드는 별도 자동 구성이라 살아있음
- `@Async`는 자동 구성 빈이 없으면 `SimpleAsyncTaskExecutor`로 fallback

---

## 3단계 — 외관은 같아도 메커니즘은 다름을 확인

### Active profiles

```
virtual
```

### 변경되는 한 가지

c07 `VirtualThreadConfig`가 활성화되어 **`applicationTaskExecutor`라는 같은 이름**으로 가상 스레드 빈을 등록.

### 가설

- 자동 구성은 2단계와 마찬가지로 OFF (Executor 빈 존재)
- 그런데 사용자 빈 이름이 `applicationTaskExecutor`라서 `@Async`가 발견함
- 사용자 빈이 가상 스레드라 결과는 1단계와 외관상 같음

### 로그에서 찾을 것

```
Negative matches:
   TaskExecutorConfiguration:
      Did not match:
         - @ConditionalOnMissingBean ... found beans of type
           'java.util.concurrent.Executor' applicationTaskExecutor
```

> 2단계와 똑같이 negative match지만, **빈 이름이 `customPlatformExecutor`가 아니라 `applicationTaskExecutor`** 입니다. 이 이름이 c07이 등록한 것.

### `/vt-check` 결과

```json
{
  "hasApplicationTaskExecutorBean": true,
  "asyncResult": {
    "isVirtual": true,
    "toString": "VirtualThread[#...]"
  }
}
```

### 1단계와 비교 — 외관은 같지만

| | 1단계 | 3단계 |
|---|---|---|
| `hasApplicationTaskExecutorBean` | true | true |
| `asyncResult.isVirtual` | true | true |
| 부트 로그 | **Positive match** | **Negative match** |
| 빈 출처 | 자동 구성 | 사용자 |
| 빈 타입 | `SimpleAsyncTaskExecutor` | `TaskExecutorAdapter` |

### 무엇을 배웠나

- **자동 구성이 켜졌는지는 결과만 봐서 모를 수 있음**. 컨디션 리포트가 진실
- 사용자 빈 이름을 `applicationTaskExecutor`로 짓느냐 다르게 짓느냐(`customPlatformExecutor`)에 따라 `@Async`가 그 빈을 발견하느냐가 갈림
- `Thread.toString()`의 형식을 보면 누가 만든 스레드인지 구분 가능

---

## 4단계 — 자동 구성을 우회하면 결과는 사용자 빈을 그대로 따른다

### Active profiles

```
pool
```

### 변경되는 한 가지

c07 `ThreadPoolConfig`가 활성화되어 같은 이름 `applicationTaskExecutor`로 **플랫폼 풀** 빈을 등록.

### 가설

- 자동 구성 OFF (3단계와 같은 메커니즘)
- 사용자 빈이 `ThreadPoolTaskExecutor`(플랫폼)
- `@Async`는 그걸 사용 → 플랫폼 스레드

### 로그에서 찾을 것

3단계와 동일한 형태의 negative match. 빈 이름은 같은 `applicationTaskExecutor`.

### `/vt-check` 결과

```json
{
  "hasApplicationTaskExecutorBean": true,
  "asyncResult": {
    "isVirtual": false,
    "name": "ThreadPoolTaskExecutor-1"
  }
}
```

### 무엇을 배웠나

- 같은 이름의 사용자 빈으로 `applicationTaskExecutor`를 등록하면 `@Async`가 그걸 사용
- yml의 `spring.threads.virtual.enabled=true`는 **자동 구성에만** 영향. 사용자 빈에는 영향 없음
- 즉 옵션을 켜도 사용자가 빈을 잘못 등록하면 가상 스레드가 안 나옴

---

## 5단계 (선택) — 두 사용자 빈 공존

### Active profiles

```
virtual,custom
```

### 가설

- 두 빈 모두 등록 (`applicationTaskExecutor` + `customPlatformExecutor`)
- 자동 구성은 OFF
- `@Async`는 `applicationTaskExecutor` 이름을 우선 발견 → c07의 가상 빈 사용
- 컨트롤러는 `customPlatformExecutor`를 이름으로 직접 조회 → 그건 플랫폼

### 로그에서 찾을 것

Negative match에 **두 빈 이름이 모두** 나옴:

```
... found beans of type 'java.util.concurrent.Executor'
applicationTaskExecutor, customPlatformExecutor
```

### `/vt-check` 결과

```json
{
  "hasApplicationTaskExecutorBean": true,
  "asyncResult":   { "isVirtual": true },
  "customExecutor":{ "isVirtual": false }
}
```

### 무엇을 배웠나

- 컨테이너에 같은 타입 빈이 여러 개여도 컨디션은 **개수 기반**이 아니라 "1개라도 있으면 OFF"
- `@Async`는 빈 이름 lookup 우선순위가 있음 (`taskExecutor` > `applicationTaskExecutor` > 타입 매칭)
- 컨트롤러처럼 **`@Qualifier` 또는 이름 기반 조회**를 쓰면 어떤 빈이든 골라 쓸 수 있음

---

## 학습 정리표 — 단계별로 무엇을 직접 확인했는가

| 단계 | 활성 프로파일 | 학습한 것 | 직접 본 증거 |
|---|---|---|---|
| 1 | (없음) | 자동 구성이 컨디션을 통과해 빈 등록 | Positive match |
| 2 | `custom` | `Executor` 빈 1개로 자동 구성 통째로 OFF | Negative match + `customPlatformExecutor` 이름 |
| 3 | `virtual` | 자동 구성이 꺼졌어도 사용자 빈으로 같은 효과 가능 | Negative match지만 결과는 1단계와 동일 |
| 4 | `pool` | 자동 구성 우회 시 결과는 사용자 빈 성격 그대로 | `ThreadPoolTaskExecutor-1` |
| 5 | `virtual,custom` | 빈이 여러 개여도 1개 기준 OFF, 이름 lookup 우선순위 | 두 빈 이름이 모두 negative에 노출 |

---

## 시나리오별 기대 결과 한눈에 비교

| | A: (비움) | B: `custom` | C: `virtual` | D: `pool` |
|---|---|---|---|---|
| `applicationTaskExecutor` 빈 출처 | **자동 구성** | 없음 | c07 사용자 빈 | c07 사용자 빈 |
| `hasApplicationTaskExecutorBean` | true | **false** | true | true |
| `asyncResult.isVirtual` | true | **false** | true | **false** |
| `customExecutor` | 없음 | 플랫폼 | 없음 | 없음 |
| `http.isVirtual` (톰캣) | true | true | true | true |

핵심 관찰:

- **A vs B**: 사용자 빈 1개로 자동 구성 통째로 OFF
- **A vs C**: 자동 구성과 사용자 가상 스레드 빈은 외관상 결과는 같음 (구분은 컨디션 리포트로)
- **C vs D**: 자동 구성이 꺼졌을 때 결과는 결국 사용자 빈의 성격을 그대로 따름
- **모든 시나리오에서 `http.isVirtual=true`**: 톰캣 워커 가상 스레드는 별도 자동 구성이라 `applicationTaskExecutor` 자동 구성 ON/OFF와 무관

---

## 컨디션 리포트 읽는 법

```
Positive matches: ...
Negative matches: ...
Exclusions:       ...
Unconditional classes: ...
```

학습 시 4가지를 항상 같이 보세요.

| 줄 | 의미 |
|---|---|
| `Positive matches:` | 활성화된 자동 구성. 1단계에서 `TaskExecutorConfiguration`이 여기 있어야 정상 |
| `Negative matches:` | 비활성화된 자동 구성 + **이유**. 컨디션이 왜 실패했는지 한 줄로 설명 |
| `Did not match: - @ConditionalOnMissingBean ... found beans ...` | 사용자 빈이 자동 구성을 막은 결정적 증거 |
| `Threading (VIRTUAL) found VIRTUAL` | yml + JDK 버전 검사가 통과했음 |

이 두 줄("Did not match"와 "Threading found")의 의미를 직접 읽어내는 능력 = **자동 구성 흐름을 이해한다는 것**입니다.

---

## 추가 실험 아이디어 (스스로 가설 세우고 검증해보기)

학습이 손에 잡히면 다음을 직접 시도해보세요. 모두 **컨디션 리포트로 미리 결과를 예측**한 뒤 실행해서 맞는지 확인하면 좋습니다.

1. `application.yml`에서 `spring.threads.virtual.enabled: false`로 바꾸고 1단계 다시: `Threading.VIRTUAL` 컨디션이 어떻게 변할까?
2. `CustomExecutorConfig`의 빈 이름을 `customPlatformExecutor`에서 `applicationTaskExecutor`로 바꾸면 시나리오 2의 `@Async` 결과가 어떻게 달라질까?
3. JDK를 17로 낮추면 yml 옵션이 켜져 있어도 `Threading.VIRTUAL.isActive()`는 어떤 결과?
4. `CustomExecutorConfig`의 `Executor`를 `Runnable::run` 같은 람다로 등록해도 자동 구성이 꺼지나? (타입 평가 동작 검증)
5. `@Bean(defaultCandidate = false)`로 빈을 등록하면 컨디션이 통과할까? (Spring 6.2 신기능)

각각 컨디션 리포트의 **어느 줄이 어떻게 바뀔지** 먼저 가설을 세우고 실행해서 맞춰보세요. 이게 자동 구성 메커니즘을 체화하는 가장 빠른 길입니다.

---

## 검증 코드 위치

```
src/main/java/ca/bazlur/modern/concurrency/c08vthread/
├── configuration/
│   ├── AsyncEnableConfig.java        # @EnableAsync 마커
│   └── CustomExecutorConfig.java     # @Profile("custom") — 시나리오 B 트리거
├── component/
│   └── AsyncThreadInspector.java     # @Async 메서드
└── controller/
    └── VirtualThreadCheckController.java   # GET /vt-check
```

함께 사용하는 c07 빈:

```
src/main/java/ca/bazlur/modern/concurrency/c07/spring/configuration/
├── VirtualThreadConfig.java          # @Profile("virtual") — 시나리오 C 트리거
└── ThreadPoolConfig.java             # @Profile("pool")    — 시나리오 D 트리거
```
