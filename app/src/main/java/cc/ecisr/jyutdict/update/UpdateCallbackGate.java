package cc.ecisr.jyutdict.update;

import java.util.concurrent.atomic.AtomicBoolean;

/** Prevents queued progress from escaping after a terminal callback. */
final class UpdateCallbackGate {
    private final AtomicBoolean finished = new AtomicBoolean();

    boolean tryProgress() {
        return !finished.get();
    }

    boolean finish() {
        return finished.compareAndSet(false, true);
    }

    boolean isFinished() {
        return finished.get();
    }
}
