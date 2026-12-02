package ca.bazlur.modern.concurrency.c08vthread.component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

@Component
public class AsyncThreadInspector {

    @Async
    public CompletableFuture<Map<String, Object>> describeAsync() {
        return CompletableFuture.completedFuture(describe(Thread.currentThread()));
    }

    private static Map<String, Object> describe(Thread thread) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("name", thread.getName());
        info.put("isVirtual", thread.isVirtual());
        info.put("toString", thread.toString());
        return info;
    }
}
