package org.comtel2000.opcua.packml;

import static org.comtel2000.opcua.packml.PackMLState.*;

import java.util.EnumSet;
import java.util.Set;

/**
 * PackML commands (the Cause methods of the PackML nodeset) with the states they are valid in and the state they lead
 * to. The source states are taken from the FromState/HasCause/ToState references of the transitions in
 * Opc.Ua.PackML.NodeSet2.xml. {@link #getCommandNumber()} is the PackML "CntrlCmd" number used by
 * Status.StateRequested and PackMLRemoteInterfaceDataType.ControlCmdNumber.
 */
public enum PackMLCommand {

    RESET(1, "Reset", RESETTING, EnumSet.of(STOPPED, COMPLETE)),
    START(2, "Start", STARTING, EnumSet.of(IDLE)),
    STOP(3, "Stop", STOPPING, EnumSet.of(RESETTING, IDLE, STARTING, EXECUTE, COMPLETING, COMPLETE, HOLDING, HELD,
        UNHOLDING, SUSPENDING, SUSPENDED, UNSUSPENDING)),
    HOLD(4, "Hold", HOLDING, EnumSet.of(STARTING, EXECUTE, SUSPENDING, SUSPENDED, UNSUSPENDING, UNHOLDING)),
    UNHOLD(5, "Unhold", UNHOLDING, EnumSet.of(HELD)),
    SUSPEND(6, "Suspend", SUSPENDING, EnumSet.of(EXECUTE)),
    UNSUSPEND(7, "Unsuspend", UNSUSPENDING, EnumSet.of(SUSPENDED)),
    ABORT(8, "Abort", ABORTING, EnumSet.complementOf(EnumSet.of(ABORTING, ABORTED))),
    CLEAR(9, "Clear", CLEARING, EnumSet.of(ABORTED)),
    /** "SC" of the Execute state, exposed as ToComplete method in the PackML nodeset */
    TO_COMPLETE(10, "ToComplete", COMPLETING, EnumSet.of(EXECUTE));

    private final int commandNumber;
    private final String browseName;
    private final PackMLState target;
    private final Set<PackMLState> sources;

    PackMLCommand(int commandNumber, String browseName, PackMLState target, Set<PackMLState> sources) {
        this.commandNumber = commandNumber;
        this.browseName = browseName;
        this.target = target;
        this.sources = sources;
    }

    public int getCommandNumber() {
        return commandNumber;
    }

    /** BrowseName of the method in the PackML type definition */
    public String getBrowseName() {
        return browseName;
    }

    public PackMLState getTarget() {
        return target;
    }

    public boolean isAllowedIn(PackMLState state) {
        return sources.contains(state);
    }

    public static PackMLCommand ofNumber(int number) {
        for (PackMLCommand c : values()) {
            if (c.commandNumber == number) {
                return c;
            }
        }
        throw new IllegalArgumentException("unknown PackML command number: " + number);
    }
}
