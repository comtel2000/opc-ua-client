package org.comtel2000.opcua.packml;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * ISA-TR88.00.02 / PackML state model and unit mode handling, independent of OPC UA.
 * <p>
 * Commands move the machine from a wait state into an acting state. An acting state completes on its own after
 * {@code actingStateDuration} ms ("SC" state complete) and the machine moves on to the next state, e.g. Starting ->
 * Execute or Stopping -> Stopped. Execute is left by a command only (Hold, Suspend, Stop, Abort, ToComplete).
 */
public class PackMLStateMachine {

    /** ProductionMaintenanceModeEnum values of the PackML nodeset */
    public enum UnitMode {
        INVALID, PRODUCE, MAINTENANCE, MANUAL;

        public int value() {
            return ordinal();
        }

        public static UnitMode of(int value) {
            if (value <= 0 || value >= values().length) {
                throw new IllegalArgumentException("unsupported unit mode: " + value);
            }
            return values()[value];
        }
    }

    public interface Listener {
        void onStateChanged(PackMLState from, PackMLState to, PackMLCommand cause);

        default void onUnitModeChanged(UnitMode from, UnitMode to) {
        }
    }

    public static class InvalidStateException extends Exception {
        private static final long serialVersionUID = 1L;

        public InvalidStateException(String message) {
            super(message);
        }
    }

    private final Logger logger = LoggerFactory.getLogger(getClass());

    private final ScheduledExecutorService scheduler;
    private final long actingStateDuration;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    private PackMLState state;
    private UnitMode unitMode = UnitMode.PRODUCE;
    private ScheduledFuture<?> pendingCompletion;

    /**
     * @param scheduler           used to complete acting states
     * @param actingStateDuration time in ms an acting state needs to complete, 0 completes immediately
     * @param initialState        usually {@link PackMLState#STOPPED} (or ABORTED after a power cycle)
     */
    public PackMLStateMachine(ScheduledExecutorService scheduler, long actingStateDuration,
                              PackMLState initialState) {
        this.scheduler = scheduler;
        this.actingStateDuration = actingStateDuration;
        this.state = initialState;
    }

    public void addListener(Listener listener) {
        listeners.add(listener);
    }

    public synchronized PackMLState getState() {
        return state;
    }

    public synchronized UnitMode getUnitMode() {
        return unitMode;
    }

    public synchronized boolean isAllowed(PackMLCommand command) {
        return command.isAllowedIn(state);
    }

    /**
     * Execute a PackML command.
     *
     * @throws InvalidStateException if the command is not allowed in the current state
     */
    public synchronized void execute(PackMLCommand command) throws InvalidStateException {
        if (!command.isAllowedIn(state)) {
            throw new InvalidStateException(command.getBrowseName() + " not allowed in state " + state.getBrowseName());
        }
        transition(command.getTarget(), command);
    }

    /**
     * Change the unit mode. Following common PackML practice a mode change is only accepted in a wait state of the
     * machine where it is safe to do so (Stopped, Idle, Aborted).
     */
    public synchronized void setUnitMode(UnitMode mode) throws InvalidStateException {
        if (mode == unitMode) {
            return;
        }
        if (state != PackMLState.STOPPED && state != PackMLState.IDLE && state != PackMLState.ABORTED) {
            throw new InvalidStateException("unit mode change not allowed in state " + state.getBrowseName());
        }
        UnitMode old = unitMode;
        unitMode = mode;
        logger.info("unit mode {} -> {}", old, mode);
        for (Listener l : listeners) {
            l.onUnitModeChanged(old, mode);
        }
    }

    /** Completes the current acting state immediately (e.g. from the machine logic). */
    public synchronized void stateComplete() {
        PackMLState next = state.next();
        if (next != null) {
            transition(next, null);
        }
    }

    private void transition(PackMLState to, PackMLCommand cause) {
        if (pendingCompletion != null) {
            pendingCompletion.cancel(false);
            pendingCompletion = null;
        }
        PackMLState from = state;
        state = to;
        logger.info("{} -> {}{}", from.getBrowseName(), to.getBrowseName(),
            cause != null ? " (" + cause.getBrowseName() + ")" : "");
        for (Listener l : listeners) {
            try {
                l.onStateChanged(from, to, cause);
            } catch (RuntimeException e) {
                logger.warn("listener failed", e);
            }
        }
        PackMLState next = to.next();
        if (next != null) {
            final PackMLState acting = to;
            pendingCompletion = scheduler.schedule(() -> {
                synchronized (PackMLStateMachine.this) {
                    if (state == acting) {
                        pendingCompletion = null;
                        transition(acting.next(), null);
                    }
                }
            }, actingStateDuration, TimeUnit.MILLISECONDS);
        }
    }
}
