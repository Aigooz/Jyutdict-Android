package cc.ecisr.jyutdict.update;

import java.util.concurrent.atomic.AtomicReference;

/** Prevents cancelled or replaced update jobs from publishing stale results. */
final class UpdateJobGate {
    private enum State {
        ACTIVE,
        COMPLETED,
        CANCELLED
    }

    private final AtomicReference<State> state = new AtomicReference<>(State.ACTIVE);
    private Runnable cancelAction;

    synchronized void setCancelAction(Runnable action) {
        cancelAction = action;
        if (state.get() == State.CANCELLED && action != null) {
            cancelAction = null;
            action.run();
        }
    }

    boolean isActive() {
        return state.get() == State.ACTIVE;
    }

    boolean complete() {
        return state.compareAndSet(State.ACTIVE, State.COMPLETED);
    }

    synchronized boolean cancel() {
        if (!state.compareAndSet(State.ACTIVE, State.CANCELLED)) {
            return false;
        }
        Runnable action = cancelAction;
        cancelAction = null;
        if (action != null) action.run();
        return true;
    }
}
