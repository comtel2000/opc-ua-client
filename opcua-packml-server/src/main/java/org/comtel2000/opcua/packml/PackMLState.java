package org.comtel2000.opcua.packml;

/**
 * The 17 states of the ISA-TR88.00.02 (PackML) state model with the StateNumber values of the official OPC UA PackML
 * nodeset (OPC 30050) and the state machine of the PackML nodeset they belong to.
 */
public enum PackMLState {

    CLEARING(1, "Clearing", Level.MACHINE, false),
    STOPPED(2, "Stopped", Level.MACHINE, true),
    STARTING(3, "Starting", Level.EXECUTE, false),
    IDLE(4, "Idle", Level.EXECUTE, true),
    SUSPENDED(5, "Suspended", Level.EXECUTE, true),
    EXECUTE(6, "Execute", Level.EXECUTE, false),
    STOPPING(7, "Stopping", Level.MACHINE, false),
    ABORTING(8, "Aborting", Level.BASE, false),
    ABORTED(9, "Aborted", Level.BASE, true),
    HOLDING(10, "Holding", Level.EXECUTE, false),
    HELD(11, "Held", Level.EXECUTE, true),
    UNHOLDING(12, "Unholding", Level.EXECUTE, false),
    SUSPENDING(13, "Suspending", Level.EXECUTE, false),
    UNSUSPENDING(14, "Unsuspending", Level.EXECUTE, false),
    RESETTING(15, "Resetting", Level.EXECUTE, false),
    COMPLETING(16, "Completing", Level.EXECUTE, false),
    COMPLETE(17, "Complete", Level.EXECUTE, true);

    /** The PackML nodeset splits the flat ISA-88 model into three nested state machines. */
    public enum Level {
        /** PackMLBaseStateMachineType: Aborting, Aborted and the composite state Cleared */
        BASE,
        /** PackMLMachineStateMachineType (sub state machine of Cleared): Clearing, Stopping, Stopped, Running */
        MACHINE,
        /** PackMLExecuteStateMachineType (sub state machine of Running): all remaining states */
        EXECUTE
    }

    private final int number;
    private final String browseName;
    private final Level level;
    private final boolean waitState;

    PackMLState(int number, String browseName, Level level, boolean waitState) {
        this.number = number;
        this.browseName = browseName;
        this.level = level;
        this.waitState = waitState;
    }

    /** StateNumber property value as defined in the nodeset */
    public int getNumber() {
        return number;
    }

    /** BrowseName of the state object in the PackML type definition */
    public String getBrowseName() {
        return browseName;
    }

    public Level getLevel() {
        return level;
    }

    /** Wait states are left by a command only, acting states complete on their own ("SC" state complete). */
    public boolean isWaitState() {
        return waitState;
    }

    public boolean isActingState() {
        return !waitState;
    }

    /** Next state after an acting state has completed, {@code null} for wait states. */
    public PackMLState next() {
        switch (this) {
            case CLEARING:
                return STOPPED;
            case STOPPING:
                return STOPPED;
            case ABORTING:
                return ABORTED;
            case RESETTING:
                return IDLE;
            case STARTING:
                return EXECUTE;
            case COMPLETING:
                return COMPLETE;
            case HOLDING:
                return HELD;
            case UNHOLDING:
                return EXECUTE;
            case SUSPENDING:
                return SUSPENDED;
            case UNSUSPENDING:
                return EXECUTE;
            default:
                return null;
        }
    }

    public static PackMLState of(int number) {
        for (PackMLState s : values()) {
            if (s.number == number) {
                return s;
            }
        }
        throw new IllegalArgumentException("unknown PackML state number: " + number);
    }
}
