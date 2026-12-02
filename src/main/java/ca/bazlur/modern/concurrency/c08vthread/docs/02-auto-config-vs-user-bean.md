# 자동 구성 vs 사용자 빈 — 누가 이기는가

## 출발점이 되는 의문

```yaml
# application.yml
spring:
  threads:
    virtual:
      enabled: true
```

```java
// VirtualThreadConfig.java
@Configuration
public class VirtualThreadConfig {
    @Bean
    public AsyncTaskExecutor applicationTaskExecutor() {  // ← 이름이 자동 구성과 동일
        return new TaskExecutorAdapter(Executors.newVirtualThreadPerTaskExecutor());
    }
}
```

이 둘을 동시에 켰을 때:
- 프로퍼티 ON → Spring Boot가 `applicationTaskExecutor` 라는 빈을 만들려고 함
- 사용자 빈 → 똑같은 이름의 `applicationTaskExecutor` 를 등록함

**같은 이름의 빈이 두 개 생기면 `BeanDefinitionOverrideException` 으로 앱이 시작 안 되어야 하는데, 왜 안 터지나?**

## 답: `@ConditionalOnMissingBean` 의 양보 정책

Spring Boot 자동 구성 코드를 보면 항상 다음과 같은 패턴이 붙어 있습니다:

```java
@Bean(name = { "applicationTaskExecutor", "taskExecutor" })
@ConditionalOnMissingBean(Executor.class)              // ← 이게 핵심
SimpleAsyncTaskExecutor applicationTaskExecutor(...) { ... }
```

`@ConditionalOnMissingBean` 의 의미:
> **"내가 만들려는 빈과 같은 종류의 빈이 컨테이너에 이미 있으면, 나는 안 만든다."**

즉 자동 구성 빈은 **"양보 정책"**을 내장하고 있습니다. 사용자가 직접 만든 빈이 있으면 자동 구성은 조용히 비켜섭니다.

## 내부 동작 — `OnBeanCondition` 의 코드

```java
if (metadata.isAnnotated(ConditionalOnMissingBean.class.getName())) {
    Spec<ConditionalOnMissingBean> spec = new Spec<>(...);
    MatchResult matchResult = this.getMatchingBeans(context, spec);
    
    if (matchResult.isAnyMatched()) {                    // 이미 빈이 있나?
        String reason = createOnMissingBeanNoMatchReason(matchResult);
        return ConditionOutcome.noMatch(spec.message().because(reason));
        //                       ^^^^^^^
        //                       자동 구성 비활성화
    }
    
    matchMessage = spec.message(matchMessage).didNotFind("any beans").atAll();
    // 빈이 없으면 → 매칭 메시지에 "발견 못 함" 추가하고 진행
}
```

흐름:
1. `@ConditionalOnMissingBean` 어노테이션이 있는지 확인
2. 컨테이너에 일치하는 빈이 **있으면** → `ConditionOutcome.noMatch` 반환 → **자동 구성 빈 등록 안 됨**
3. 일치하는 빈이 **없으면** → 진행 → 자동 구성 빈 등록

### `noMatch` 의미가 헷갈릴 수 있는 부분

> **"빈이 있으면 매칭됐는데 왜 `noMatch`?"**

`@ConditionalOnMissingBean` 의 조건문은 "빈이 **없어야** 통과(match)"입니다.
- 빈이 **있음** → 조건 **실패** → `noMatch` (자동 구성 안 함)
- 빈이 **없음** → 조건 **성공** → `match` (자동 구성 진행)

이름은 직관과 반대지만, 코드의 일관성을 위해 그렇게 되어 있습니다.

## 처리 순서 — "먼저 등록"이 아니라 "단계가 분리됨"

흔히 "먼저 등록한 빈이 이긴다"고 이해하지만, 정확히는 **단계가 분리되어 있어서 사용자 빈이 먼저 처리되는 구조**입니다.

```
[1단계] @ComponentScan  →  사용자 @Configuration 처리
            └─ VirtualThreadConfig 발견
            └─ BeanDefinition 등록  (아직 인스턴스화 X)

[2단계] @EnableAutoConfiguration  →  자동 구성 처리
            └─ TaskExecutionAutoConfiguration 의 @Conditional 평가
            └─ "Executor 타입 빈이 이미 있나?" → YES
            └─ ConditionOutcome.noMatch  →  자동 구성 빈 등록 X

[3단계] 누군가 빈을 처음 요청  →  인스턴스화
            └─ VirtualThreadConfig.applicationTaskExecutor() 호출
            └─ TaskExecutorAdapter 객체 생성
```

핵심:
- **Spring Boot 가 `@AutoConfiguration` 을 의도적으로 가장 나중에 처리**합니다
- 그 시점에 사용자 빈은 이미 BeanDefinition 으로 등록돼 있음
- 자동 구성이 그것을 보고 "비켜섭니다"

## 시나리오별 결과

### 시나리오 A: 프로퍼티만 ON

```yaml
spring.threads.virtual.enabled: true
```

```
컨테이너에 Executor 타입 사용자 빈 없음
   ↓
자동 구성 활성화
   ↓
applicationTaskExecutor (가상 스레드 SimpleAsyncTaskExecutor) 등록
```

→ 모든 영역 가상 스레드 ✅

### 시나리오 B: 프로퍼티 ON + 사용자 가상 스레드 빈

```yaml
spring.threads.virtual.enabled: true
```

```java
@Bean
public AsyncTaskExecutor applicationTaskExecutor() {
    return new TaskExecutorAdapter(Executors.newVirtualThreadPerTaskExecutor());
}
```

```
컨테이너에 사용자 Executor 빈 있음
   ↓
자동 구성의 applicationTaskExecutor 는 양보 (등록 X)
   ↓
사용자 빈만 등록됨 (이것도 가상 스레드라 결과는 동일)
```

→ 결과적으로 가상 스레드 ✅ (사용자 빈 사용)
→ Tomcat, `@Scheduled` 등은 자동 구성이 처리 → 가상 스레드 ✅

### 시나리오 C: 프로퍼티 ON + 사용자 풀 기반 빈 (함정!)

```yaml
spring.threads.virtual.enabled: true
```

```java
@Bean
public AsyncTaskExecutor applicationTaskExecutor() {
    ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
    executor.setCorePoolSize(10);
    executor.initialize();
    return executor;
}
```

```
컨테이너에 사용자 Executor 빈 있음 (풀 기반!)
   ↓
자동 구성의 applicationTaskExecutor 는 양보 (등록 X)
   ↓
@Async 영역은 풀 기반으로 동작 (가상 스레드 무력화!)
   ↓
Tomcat, @Scheduled 등은 자동 구성이 처리 → 가상 스레드
```

→ **`@Async` 만 의도와 다르게 풀 기반으로 동작**
→ 프로퍼티는 켰지만 일부 영역에서 무력화됨

이 함정은 [03-bean-matching-rules.md](./03-bean-matching-rules.md) 에서 더 자세히 다룹니다.

## 같은 이름의 사용자 빈 두 개는 깨진다

자동 구성의 양보는 사용자 빈끼리는 보호해주지 않습니다.

```java
// VirtualThreadConfig.java
@Bean
public AsyncTaskExecutor applicationTaskExecutor() { ... }

// ThreadPoolConfig.java  ← 둘 다 컴포넌트 스캔 대상
@Bean
public AsyncTaskExecutor applicationTaskExecutor() { ... }
```

→ 같은 이름의 사용자 빈 두 개 → **`BeanDefinitionOverrideException`** → 시작 실패
→ 프로퍼티를 켜든 안 켜든 똑같이 깨짐

해결: `@Profile` 이나 `@ConditionalOnProperty` 로 한쪽만 활성화

## `TomcatProtocolHandlerCustomizer` 는 다르다

`TomcatProtocolHandlerCustomizer` 는 `@ConditionalOnMissingBean` 보호가 **없습니다**. List 로 누적되는 빈이라서 자동 구성 + 사용자 정의 둘 다 등록됩니다.

```java
// 자동 구성이 등록한 customizer 1개
// + 사용자 TomcatConfig 의 customizer 1개
// = 둘 다 호출됨

protocolHandler.setExecutor(autoConfigExecutor);    // 1번 customizer
protocolHandler.setExecutor(userExecutor);          // 2번 customizer (이게 이김)
```

`setExecutor` 는 단일 setter 라 **나중에 호출된 것이 이깁니다**. `@Order` 로 강제할 수 있습니다.

→ "충돌은 안 나지만 중복 등록"이 일어남. 의미상 한쪽 제거가 깔끔.

## 정리

| 빈 종류 | 보호 메커니즘 | 같이 두면 |
|---|---|---|
| `applicationTaskExecutor` | `@ConditionalOnMissingBean(Executor.class)` | 자동 구성이 양보, 사용자 빈만 사용 |
| `taskScheduler` | `@ConditionalOnMissingBean(TaskScheduler.class)` | 자동 구성이 양보 |
| `TomcatProtocolHandlerCustomizer` | **없음** | 둘 다 실행, 마지막 호출이 이김 |
| 같은 이름의 사용자 빈 두 개 | **없음** | `BeanDefinitionOverrideException` |

## 한 줄 요약

> **"충돌이 안 나는 이유는 프로퍼티 덕이 아니다.
>  자동 구성 빈에 붙은 `@ConditionalOnMissingBean` 이 사용자 빈을 보고 알아서 양보하기 때문이다."**

## 다음에 읽을 것

`@ConditionalOnMissingBean(Executor.class)` 가 **타입 기반**이라는 사실에서 발생하는 함정 → [03-bean-matching-rules.md](./03-bean-matching-rules.md)
