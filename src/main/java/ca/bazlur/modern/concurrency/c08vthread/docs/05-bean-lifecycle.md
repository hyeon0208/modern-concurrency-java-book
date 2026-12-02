# 빈 등록 → 양보 → 인스턴스화 → 탐색 라이프사이클

## 출발점이 되는 코드

```java
@Configuration
public class VirtualThreadConfig {

    @Bean
    public AsyncTaskExecutor applicationTaskExecutor() {
        return new TaskExecutorAdapter(Executors.newVirtualThreadPerTaskExecutor());
    }
}
```

이 한 줄짜리 빈이 등록되고 사용되기까지 **4단계**를 거칩니다.

```
[1단계] 등록    → BeanDefinition 만들기
[2단계] 양보   → 자동 구성이 비켜서기
[3단계] 생성   → 메서드 호출해 인스턴스 만들기
[4단계] 탐색   → 누군가 빈을 찾을 때 매칭
```

각 단계는 **서로 다른 키**(이름/타입)를 사용합니다. 이걸 이해하면 앞 문서들의 모든 함정이 풀립니다.

---

## [1단계] 등록 — `BeanDefinition` 생성

Spring 이 `@Bean` 메서드를 만나면 **BeanDefinition** 을 만들어 컨테이너에 등록합니다.

| 속성 | 값 | 결정 근거 |
|---|---|---|
| 이름 | `applicationTaskExecutor` | `@Bean` 에 `name` 미지정 → **메서드 이름**이 그대로 빈 이름 |
| 타입 | `AsyncTaskExecutor` (← `TaskExecutor` ← `Executor`) | 메서드 반환 타입 |
| 팩토리 | `VirtualThreadConfig#applicationTaskExecutor` | `@Configuration` 클래스의 메서드 |
| 스코프 | `singleton` | 기본값 |
| 별칭 | 없음 | 이름이 한 개만 |
| 인스턴스화 | **아직 안 됨** | 첫 사용 시점에 |

### 이름 변경 예시

```java
@Bean
public AsyncTaskExecutor applicationTaskExecutor() { ... }
// 이름: "applicationTaskExecutor"

@Bean("myCustomExecutor")
public AsyncTaskExecutor applicationTaskExecutor() { ... }
// 이름: "myCustomExecutor" (메서드 이름 무시)

@Bean(name = {"primary", "alias1", "alias2"})
public AsyncTaskExecutor applicationTaskExecutor() { ... }
// 주 이름: "primary", 별칭: "alias1", "alias2"
```

### 타입 결정의 미묘함

```java
@Bean
public AsyncTaskExecutor applicationTaskExecutor() { ... }
// 타입: AsyncTaskExecutor (선언 타입)

@Bean
public TaskExecutorAdapter applicationTaskExecutor() { ... }
// 타입: TaskExecutorAdapter (선언 타입)

@Bean
public Object applicationTaskExecutor() {
    return new TaskExecutorAdapter(...);
}
// 타입: TaskExecutorAdapter (실제 반환 객체 — Spring 이 추론)
```

→ 보통 **선언 타입(메서드 반환 타입)** 으로 등록됩니다. `@ConditionalOnMissingBean(Executor.class)` 같은 가드는 등록된 타입의 **상위 타입까지 매칭**하므로 `AsyncTaskExecutor` 도 `Executor` 로 매칭됩니다.

---

## [2단계] 양보 — 자동 구성의 `@ConditionalOnMissingBean` 평가

Spring Boot 의 처리 순서:

```
ApplicationContext 시작
   ├─ @ComponentScan
   │     └─ VirtualThreadConfig 발견
   │     └─ BeanDefinition 등록 (1단계 완료)
   │
   └─ @EnableAutoConfiguration  ← 의도적으로 마지막에 처리
         ├─ TaskExecutionAutoConfiguration 의 @Conditional 평가
         │     └─ @ConditionalOnMissingBean(Executor.class)
         │            └─ 컨테이너 스캔: Executor 타입 빈 있나?
         │            └─ "applicationTaskExecutor" (사용자 빈) 발견
         │            └─ ConditionOutcome.noMatch
         │            └─ 자동 구성 빈 등록 X
         │
         └─ TaskSchedulingAutoConfiguration 의 @Conditional 평가
               └─ @ConditionalOnMissingBean(TaskScheduler.class)
                      └─ 사용자 TaskScheduler 빈 없음 → match
                      └─ 자동 구성의 taskScheduler 등록 (가상 스레드)
```

핵심 포인트:
- **사용자 컨피그가 자동 구성보다 먼저** 처리됨 (Boot 의 의도된 설계)
- 자동 구성은 컨테이너를 둘러보고 **이미 있으면 양보**

### 더 자세히 — `OnBeanCondition` 코드

```java
if (metadata.isAnnotated(ConditionalOnMissingBean.class.getName())) {
    Spec<ConditionalOnMissingBean> spec = new Spec<>(...);
    MatchResult matchResult = this.getMatchingBeans(context, spec);
    
    if (matchResult.isAnyMatched()) {
        return ConditionOutcome.noMatch(spec.message().because(reason));
        // ↑ 사용자 빈 발견 → noMatch → 자동 구성 등록 X
    }
    matchMessage = spec.message(matchMessage).didNotFind("any beans").atAll();
}
```

`noMatch` 의 의미: **"이 자동 구성은 적용하지 않음"**. 빈이 있어서 매칭됐지만, `@ConditionalOnMissingBean` 의 조건은 "빈이 없어야 통과" 이므로 결과는 noMatch.

---

## [3단계] 생성 — 첫 사용 시점에 메서드 호출

빈 인스턴스는 **누군가 처음 요청할 때** 생성됩니다 (lazy 또는 eager init 정책에 따라).

```
첫 요청 (예: @Autowired 주입, getBean 호출)
   ↓
ApplicationContext.getBean("applicationTaskExecutor")
   ↓
싱글톤 캐시에 있나? → 없음
   ↓
@Configuration 의 CGLIB 프록시 객체에 메서드 호출
   ↓
proxy.applicationTaskExecutor()
   ↓
new TaskExecutorAdapter(Executors.newVirtualThreadPerTaskExecutor())
   ↓
싱글톤 캐시에 저장
   ↓
호출자에게 반환
```

이후 모든 호출은 **캐시된 동일 인스턴스**를 반환합니다.

### `@Configuration` 의 CGLIB 프록시

```java
@Configuration                 // proxyBeanMethods = true (기본)
public class VirtualThreadConfig {
    @Bean
    public AsyncTaskExecutor applicationTaskExecutor() { ... }

    @Bean
    public AnotherBean another() {
        return new AnotherBean(applicationTaskExecutor());
        // ↑ 직접 호출처럼 보이지만, CGLIB 프록시가 가로채서
        //   싱글톤 캐시에서 같은 인스턴스를 돌려줌
    }
}
```

`proxyBeanMethods = false` 로 설정하면 프록시가 없어서 매 호출마다 새 인스턴스가 만들어집니다 (성능 우선 시 사용).

---

## [4단계] 탐색 — 누군가 빈을 찾을 때

이 단계가 **컨슈머 종류마다 다릅니다**.

### 4-1. `@Autowired` (타입 기반)

```java
@Service
public class MyService {
    @Autowired
    private AsyncTaskExecutor executor;
    // → AsyncTaskExecutor 타입의 빈 단일 매칭
    // → 사용자 빈 발견 → 주입
}
```

### 4-2. `@Qualifier` (이름 기반)

```java
@Service
public class MyService {
    @Autowired
    @Qualifier("applicationTaskExecutor")
    private Executor executor;
    // → 이름 "applicationTaskExecutor" 의 빈 검색
    // → 사용자 빈 발견 → 주입
}
```

### 4-3. `@Async` (복합 — 이름 우선, 타입 폴백)

```java
@Service
public class MyService {
    @Async                   // 이름 미지정 → 타입 우선 매칭
    public void task1() { ... }

    @Async("myExecutor")     // 이름 명시 → 그 이름으로 검색
    public void task2() { ... }
}
```

탐색 순서 (`AsyncExecutionAspectSupport.determineAsyncExecutor()`):
```
1. @Async("이름") 명시? → 그 이름으로 검색
2. TaskExecutor 타입 단일 매칭
3. 이름 "taskExecutor" 폴백
4. Executor 타입 단일 매칭
5. SimpleAsyncTaskExecutor 최종 폴백
```

### 4-4. MVC 비동기 (Spring MVC 의 별도 룰)

```java
@RestController
public class MyController {
    @GetMapping("/async")
    public Callable<String> asyncEndpoint() {
        return () -> "result";
        // 처리 익스큐터: applicationTaskExecutor 우선, 없으면 mvcAsyncTaskExecutor
    }
}
```

---

## 단계와 키를 한눈에

| 단계 | 무엇이 일어나나 | 사용하는 키 |
|---|---|---|
| [1] 등록 | BeanDefinition 생성 | 이름 + 타입 |
| [2] 양보 | `@ConditionalOnMissingBean` 평가 | **타입 (상위 포함)** |
| [3] 생성 | 메서드 실행, 인스턴스화 | (해당 없음) |
| [4] 탐색 | 컨슈머가 빈 찾기 | 컨슈머마다 다름 (타입/이름/혼합) |

이 단계와 키가 다르다는 사실이 모든 함정의 근원입니다:
- [2] 가 타입 기반이라 → 이름 다른 빈도 자동 구성을 무력화 (03 문서)
- [4] 가 컨슈머마다 달라 → `@Async` 는 폴백으로도 잡지만 `@Qualifier` 는 정확히 이름 매칭

---

## 시간순으로 추적해보기

```java
@Configuration
public class VirtualThreadConfig {
    @Bean
    public AsyncTaskExecutor applicationTaskExecutor() {
        System.out.println(">>> 메서드 호출됨");
        return new TaskExecutorAdapter(
            Executors.newVirtualThreadPerTaskExecutor());
    }
}

@Service
public class RemoteApiService {
    public RemoteApiService(@Qualifier("applicationTaskExecutor") Executor exec) {
        System.out.println(">>> RemoteApiService 생성, exec = " + exec);
    }

    @Async
    public void doWork() {
        System.out.println(">>> doWork on " + Thread.currentThread());
    }
}
```

타임라인:

```
T0  Spring Context 시작
T1  ComponentScan: VirtualThreadConfig, RemoteApiService 발견
    BeanDefinition 등록 (인스턴스 X)
T2  AutoConfig 평가
    @ConditionalOnMissingBean(Executor.class) → 사용자 빈 발견 → 양보
T3  RemoteApiService 의존성 주입 시작
    @Qualifier("applicationTaskExecutor") 해석
    → ApplicationContext.getBean("applicationTaskExecutor")
    → 싱글톤 캐시 miss
    → VirtualThreadConfig.applicationTaskExecutor() 호출
       콘솔: ">>> 메서드 호출됨"
    → TaskExecutorAdapter 인스턴스 생성, 캐시
T4  RemoteApiService 생성자 호출
    콘솔: ">>> RemoteApiService 생성, exec = TaskExecutorAdapter@..."
T5  애플리케이션 코드에서 doWork() 호출
    @Async AOP 가가로채서 익스큐터 결정 (타입 단일 매칭 → applicationTaskExecutor)
    적터의 submit() 호출 → 가상 스레드 spawn
    콘솔: ">>> doWork on VirtualThread[#XX]/..."
```

---

## 한 줄 요약

> **"등록은 이름·타입을 가진 BeanDefinition으로,
>  양보는 타입 기반 조건으로,
>  사용은 컨슈머에 따라 타입 우선 또는 이름 우선으로.
>  세 단계가 서로 다른 키를 쓰기 때문에 직관적인 단순화는 위험하다."**

## 다음에 읽을 것

`TaskExecutorAdapter` 가 정확히 무엇인지 → [06-task-executor-adapter.md](./06-task-executor-adapter.md)
