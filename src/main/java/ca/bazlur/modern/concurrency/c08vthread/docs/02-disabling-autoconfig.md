# 02 — 사용자가 빈을 등록하면 왜 자동 구성이 꺼지는가

## 답할 질문

> 내가 `@Bean Executor myPool()` 하나를 추가했더니 가상 스레드가 안 나온다.
> 왜 자동 구성된 `applicationTaskExecutor` 대신 내 빈만 사용되는가?

## 한 줄 답

`TaskExecutorConfiguration` 클래스에 `@ConditionalOnMissingBean(Executor.class)`가
**클래스 레벨**로 붙어 있어서, `Executor` 타입 빈이 컨테이너에 단 1개라도 발견되면
**클래스 통째로** 컨테이너에 등록되지 않는다.

---

## 어디서 결정되는가 — 정확한 코드 한 줄

```java
@Configuration(proxyBeanMethods = false)
@ConditionalOnMissingBean(Executor.class)        // ← 이 한 줄
static class TaskExecutorConfiguration {
    @Bean(...)
    @ConditionalOnThreading(Threading.VIRTUAL)
    SimpleAsyncTaskExecutor applicationTaskExecutorVirtualThreads(...) { ... }

    @Bean(...)
    @ConditionalOnThreading(Threading.PLATFORM)
    ThreadPoolTaskExecutor applicationTaskExecutor(...) { ... }
}
```

이 한 줄이 자동 구성의 **마스터 스위치**다.

---

## 내부 동작 — `OnBeanCondition` 핵심 코드

`@ConditionalOnMissingBean`은 `OnBeanCondition`이라는 `Condition` 구현체에
위임된다. 그 안의 핵심 분기 (3.3.5 line 123–132):

```java
if (metadata.isAnnotated(ConditionalOnMissingBean.class.getName())) {
    Spec<ConditionalOnMissingBean> spec = new Spec<>(...);
    MatchResult matchResult = this.getMatchingBeans(context, spec);
    if (matchResult.isAnyMatched()) {                                        // ← 핵심
        String reason = this.createOnMissingBeanNoMatchReason(matchResult);
        return ConditionOutcome.noMatch(spec.message().because(reason));     // ← 자동 구성 차단
    }
    matchMessage = spec.message(matchMessage).didNotFind("any beans").atAll();
}
```

키 메서드는 **`isAnyMatched()`** — "하나라도(any) 매치되면" 즉시 `noMatch`.
즉 사용자가 등록한 `Executor` 타입 빈이 **단 1개**만 발견되어도 컨디션은 실패.

---

## "Executor 빈"의 정확한 범위

`@ConditionalOnMissingBean(Executor.class)`는 타입 기반 검사다.
다음이 모두 카운트된다.

```java
@Bean Executor x()                  // ✓ 정확히 같은 타입
@Bean ExecutorService x()           // ✓ Executor 자손
@Bean ScheduledExecutorService x()  // ✓
@Bean TaskExecutor x()              // ✓ Spring의 TaskExecutor도 Executor 확장
@Bean AsyncTaskExecutor x()         // ✓
@Bean ThreadPoolTaskExecutor x()    // ✓
@Bean SimpleAsyncTaskExecutor x()   // ✓
```

전부 `java.util.concurrent.Executor`를 직간접 구현/상속.

### 빈 이름은 무관하다

```java
@Bean(name = "applicationTaskExecutor")
public Executor x() { ... }         // ✓ 카운트
@Bean(name = "myAwesomePool")
public Executor y() { ... }         // ✓ 카운트
@Bean(name = "qux")
public Executor z() { ... }         // ✓ 카운트
```

이름은 검사 대상이 아니다. 오직 **타입**.

---

## 왜 클래스 레벨에 붙였나? 메서드 레벨에 붙이면 안 됐나?

이 질문이 핵심이다. 디자인 결정의 의도를 보자.

### 만약 메서드 레벨이었다면

```java
// 가상의 시나리오 — 실제 코드 아님
@Configuration
static class HypotheticalConfig {

    @Bean
    @ConditionalOnMissingBean(name = "applicationTaskExecutor")  // 메서드별 검사
    SimpleAsyncTaskExecutor applicationTaskExecutorVirtualThreads(...) { ... }

    @Bean
    @ConditionalOnMissingBean(name = "applicationTaskExecutor")
    ThreadPoolTaskExecutor applicationTaskExecutor(...) { ... }
}
```

이러면 사용자가 `myPool`이라는 이름으로 `Executor` 빈을 등록해도,
`applicationTaskExecutor` 이름의 빈이 없으면 자동 구성된 빈이 그대로 등록된다.
컨테이너에 **사용자 빈 + 자동 구성 빈** 두 개가 공존.

### 그게 왜 문제인가?

- `@Async`는 fallback 우선순위로 `taskExecutor` 이름의 빈을 찾는다. 사용자가 의도해서 만든 `myPool`은 무시된다.
- 사용자는 "내가 빈을 만들었는데 왜 안 쓰여?"라고 혼란
- 두 Executor가 같은 앱에 공존 → 어떤 곳에서 어느 것이 쓰이는지 추적 어려움

### 클래스 레벨이면

사용자가 `Executor`를 등록한 시점에 **자동 구성은 사라진다**. 사용자 빈 이름이 무엇이든.
- 책임이 명확해진다: "내가 등록한 그 빈이 자동 구성을 대체했다"
- `@Async`가 빈을 못 찾으면 `SimpleAsyncTaskExecutor` fallback (Spring Framework 자체 메커니즘) → 동작은 하되 가상 스레드는 아님 → 사용자가 fallback을 의식하게 됨

**의도된 trade-off**: 사용자 빈 한 개로 **모든 자동 구성을 양보**한다.

---

## 구체 예시 — 4가지 경우

### 경우 1: 사용자 빈 0개

```java
// 사용자 코드 없음
```

```
컨디션: @ConditionalOnMissingBean(Executor.class) — 빈 발견 0개 → 통과
결과: applicationTaskExecutor 자동 등록 (가상 스레드)
@Async: 자동 구성된 빈 사용 → 가상 스레드
```

### 경우 2: 사용자가 같은 이름으로 등록

```java
@Bean(name = "applicationTaskExecutor")
public AsyncTaskExecutor applicationTaskExecutor() {
    return new ThreadPoolTaskExecutor();   // 평범한 플랫폼 풀
}
```

```
컨디션: @ConditionalOnMissingBean(Executor.class) — 빈 발견 1개 → 실패
결과: TaskExecutorConfiguration 클래스 통째로 OFF
@Async: 빈 이름 'applicationTaskExecutor' 발견 → 사용자 빈 사용 → 플랫폼 스레드
```

### 경우 3: 사용자가 다른 이름으로 등록

```java
@Bean
public Executor customPlatformExecutor() {
    return Executors.newFixedThreadPool(4);
}
```

```
컨디션: @ConditionalOnMissingBean(Executor.class) — 빈 발견 1개 → 실패
결과: TaskExecutorConfiguration 클래스 통째로 OFF
@Async: 'taskExecutor'/'applicationTaskExecutor' 둘 다 못 찾음
       → SimpleAsyncTaskExecutor fallback (매 호출마다 새 플랫폼 스레드)
```

이 경우가 가장 함정. 사용자는 자기 빈이 쓰일 거라 기대하지만,
`@Async`는 다른 곳에서 자체 fallback을 만든다.

### 경우 4: 사용자가 가상 스레드로 직접 등록

```java
@Bean
public AsyncTaskExecutor applicationTaskExecutor() {
    return new TaskExecutorAdapter(Executors.newVirtualThreadPerTaskExecutor());
}
```

```
컨디션: @ConditionalOnMissingBean(Executor.class) — 빈 발견 1개 → 실패
결과: TaskExecutorConfiguration 클래스 통째로 OFF
@Async: 빈 이름 'applicationTaskExecutor' 발견 → 사용자 빈 사용 → 가상 스레드
```

자동 구성과 결과가 같지만 메커니즘은 다르다.
**컨디션 리포트로만 구분 가능** (Positive vs Negative).

---

## 빌더는 살아있다 — 자동 구성을 부분적으로 활용하는 우회

`@ConditionalOnMissingBean(Executor.class)`는
**`TaskExecutorConfiguration`에만** 붙어 있다. 빌더 클래스에는 없다.

```java
@Configuration(proxyBeanMethods = false)
// ← @ConditionalOnMissingBean 없음!
static class SimpleAsyncTaskExecutorBuilderConfiguration {
    @Bean
    @ConditionalOnThreading(Threading.VIRTUAL)
    SimpleAsyncTaskExecutorBuilder simpleAsyncTaskExecutorBuilderVirtualThreads() { ... }
}
```

즉 사용자가 `Executor`를 등록해도 `SimpleAsyncTaskExecutorBuilder` 빈은
여전히 등록된다. 이걸 활용하면 자동 구성 우회 + 빌더 편의성 모두 챙길 수 있다.

```java
@Bean
public Executor applicationTaskExecutor(SimpleAsyncTaskExecutorBuilder builder) {
    // 빌더에는 이미 virtualThreads(true)가 적용되어 있음 (yml로 켰으면)
    return builder
        .threadNamePrefix("custom-")
        .taskTerminationTimeout(Duration.ofSeconds(30))
        .build();
}
```

### 의도된 trade-off

자동 구성 팀의 시그널이다.
- **"전체 자동 구성을 그대로 쓰고 싶은가?"** → 사용자 빈 등록 X
- **"내 Executor를 쓰되 자동 구성 빌더의 디테일은 가져가고 싶은가?"** → 빌더 주입
- **"완전히 다른 Executor를 쓰고 싶은가?"** → 빌더도 무시하고 직접 만들기

세 단계의 점진적 우회 경로를 제공한다.

---

## 컨디션 리포트로 직접 보기

`-Ddebug=true`로 부팅하면 컨디션 평가 결과가 로그에 찍힌다.

### 사용자 빈 0개일 때 (자동 구성 ON)

```
Positive matches:
   TaskExecutorConfiguration matched:
      - @ConditionalOnMissingBean (types: java.util.concurrent.Executor;
        SearchStrategy: all) did not find any beans (OnBeanCondition)
```

키 문구: **"did not find any beans"** — 0개 → 통과.

### 사용자 빈 1개 등록 시 (자동 구성 OFF)

```
Negative matches:
   TaskExecutorConfiguration:
      Did not match:
         - @ConditionalOnMissingBean (types: java.util.concurrent.Executor;
           SearchStrategy: all) found beans of type 'java.util.concurrent.Executor'
           customPlatformExecutor (OnBeanCondition)
```

키 문구: **"found beans of type ... customPlatformExecutor"**.
빈 이름까지 명시되어 어느 빈이 자동 구성을 막았는지 정확히 알 수 있다.

### 추가로 관찰되는 것

자동 구성이 OFF되면 `applicationTaskExecutorVirtualThreads`/`applicationTaskExecutor`
메서드는 negative matches에 **나타나지도 않는다**.
클래스가 거부되어 메서드 평가 단계까지 가지 않은 증거.

---

## 정리

1. **클래스 레벨 `@ConditionalOnMissingBean(Executor.class)`** 가 마스터 스위치
2. `Executor` 타입에 할당 가능한 빈이 단 1개라도 있으면 클래스 OFF
3. 빈 이름은 무관, 오직 타입
4. 클래스가 OFF되면 안의 모든 `@Bean`이 사라짐
5. 빌더는 별도 클래스라 살아있어 우회 경로 제공
6. 디자인 의도: 빈 충돌 방지 + 사용자 의도 우선 + 책임 명확화

## 다음 문서

- "그럼 톰캣과 스케줄러는?" → [03-scope-of-virtual-threads.md](03-scope-of-virtual-threads.md)
