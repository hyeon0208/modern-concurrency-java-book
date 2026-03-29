package ca.bazlur.modern.concurrency.c04;

import module java.base;

public class RateLimitedJoiner<T>
        implements StructuredTaskScope.Joiner<T, List<T>> {

    private final Semaphore semaphore;                                  // ① 동시에 실행될 수 있는 최대 작업 수
    private final Queue<T> results = new ConcurrentLinkedQueue<>();
    private final Queue<Throwable> failures = new ConcurrentLinkedQueue<>();

    public RateLimitedJoiner(int maxConcurrentTasks) {
        this.semaphore = new Semaphore(maxConcurrentTasks);             // ② 최대 작업 수를 설정
    }

//    @Override
//    public boolean onFork(StructuredTaskScope.Subtask<? extends T> subtask) {
//        try {
//            semaphore.acquire();                                          // ③ 작업을 시작하기 전에 락을 획득
//        } catch (InterruptedException e) {
//            Thread.currentThread().interrupt();
//        }
//        return false;                                                   // ④ 작업을 시작할 수 있음을 나타냄
//    }

//    @Override
//    public boolean onComplete(StructuredTaskScope.Subtask<? extends T> subtask) {
//        switch (subtask.state()) {
//            case SUCCESS -> results.add(subtask.get());                   // ⑤
//            case FAILED -> failures.add(subtask.exception());             // ⑥
//            case UNAVAILABLE -> failures.add(new RuntimeException("Task cancelled"));
//        }
//
//        semaphore.release();       // ⑦
//        return false;                  // ⑧
//    }
//
//    @Override
//    public List<T> result() {
//        return results.stream().toList();
//    }

    @Override
    public boolean onComplete(StructuredTaskScope.Subtask<? extends T> subtask) {
        switch (subtask.state()) {
            case SUCCESS -> results.add(subtask.get());
            case FAILED -> {
                failures.add(subtask.exception());
                return true;  // scope 취소 → 나머지 subtask 중단
            }
            case UNAVAILABLE -> failures.add(new RuntimeException("Task cancelled"));
        }

        return false;
    }

    @Override
    public List<T> result() throws Throwable {
        if (!failures.isEmpty()) {
            throw failures.peek();  // 첫 번째 실패 예외를 던짐
        }
        return results.stream().toList();
        // result()에서 던진 예외가 FailedException.getCause()로 전달됨
    }
}
