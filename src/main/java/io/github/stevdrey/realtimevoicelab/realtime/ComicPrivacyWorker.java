package io.github.stevdrey.realtimevoicelab.realtime;

import java.nio.file.Path;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One worker per application session manager, with a lazily initialized local model. */
final class ComicPrivacyWorker implements AutoCloseable {
    private static final ComicPrivacy RULES_ONLY = new ComicPrivacy(
            (input, detail) -> new ComicPrivacy.Scores(0, 0, 1));
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), Thread.ofPlatform().daemon().name("rvl-comic-privacy").factory());
    private final ComicPrivacy policy;
    private volatile LayaClassifier classifier;

    ComicPrivacyWorker(Path modelDirectory) {
        this.policy = new ComicPrivacy((input, detail) -> {
            var model = classifier;
            if (model == null) {
                model = new LayaClassifier(modelDirectory);
                classifier = model;
            }
            return model.decide(input, detail);
        });
    }

    ComicPrivacyWorker(ComicPrivacy.Judge judge) {
        this.policy = new ComicPrivacy(judge);
    }

    ComicPrivacy.Result review(ComicPrivacy.Input input) {
        return review(policy, input, null);
    }

    static ComicPrivacy.Result reviewRules(ComicPrivacy.Input input) {
        return review(RULES_ONLY, input, null);
    }

    static ComicPrivacy.Result reviewProjectItem(ComicPrivacy.Input input, Storyboard.Kind kind) {
        return review(RULES_ONLY, input, kind);
    }

    private static ComicPrivacy.Result review(ComicPrivacy policy, ComicPrivacy.Input input, Storyboard.Kind projectItem) {
        try {
            return policy.review(input, projectItem);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception | LinkageError unavailable) {
            // A failed review never appends the unfiltered submission.
        }
        return ComicPrivacy.Result.unavailable(input.language());
    }

    void execute(FutureTask<Void> job) {
        executor.execute(job);
    }

    void cancel(FutureTask<Void> job) {
        job.cancel(true);
        executor.remove(job);
        var model = classifier;
        if (model != null) {
            model.cancelInference();
        }
    }

    @Override
    public void close() {
        if (executor.getPoolSize() != 0) {
            executor.execute(() -> {
                var model = classifier;
                classifier = null;
                if (model != null) {
                    model.close();
                }
            });
        }
        executor.shutdown();
    }
}
