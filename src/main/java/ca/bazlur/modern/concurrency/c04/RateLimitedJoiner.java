package ca.bazlur.modern.concurrency.c04;

import module java.base;

public class RateLimitedJoiner<T>
        implements StructuredTaskScope.Joiner<T, List<T>> {

    private final Queue<T> results = new ConcurrentLinkedQueue<>();
    private final Queue<Throwable> failures = new ConcurrentLinkedQueue<>();

    @Override
    public boolean onComplete(StructuredTaskScope.Subtask<? extends T> subtask) {
        switch (subtask.state()) {
            case SUCCESS -> results.add(subtask.get());
            case FAILED -> failures.add(subtask.exception());
            case UNAVAILABLE -> failures.add(new RuntimeException("Task cancelled"));
        }
        return false;
    }

    // Cancel scope immediately on failure (use with subtask-level semaphore only):
    //
    // @Override
    // public boolean onComplete(StructuredTaskScope.Subtask<? extends T> subtask) {
    //     switch (subtask.state()) {
    //         case SUCCESS -> results.add(subtask.get());
    //         case FAILED -> {
    //             failures.add(subtask.exception());
    //             return true;  // cancel scope → remaining subtasks interrupted
    //         }
    //         case UNAVAILABLE -> failures.add(new RuntimeException("Task cancelled"));
    //     }
    //     return false;
    // }

    @Override
    public List<T> result() throws Throwable {
        if (!failures.isEmpty()) {
            throw failures.peek();
        }
        return results.stream().toList();
    }
}
