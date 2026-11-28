package org.comtel2000.opcua.packml;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.comtel2000.opcua.packml.PackMLStateMachine.InvalidStateException;
import org.comtel2000.opcua.packml.PackMLStateMachine.UnitMode;
import org.eclipse.milo.opcua.sdk.core.Reference;
import org.eclipse.milo.opcua.sdk.server.OpcUaServer;
import org.eclipse.milo.opcua.sdk.server.api.DataItem;
import org.eclipse.milo.opcua.sdk.server.api.ManagedNamespaceWithLifecycle;
import org.eclipse.milo.opcua.sdk.server.api.MonitoredItem;
import org.eclipse.milo.opcua.sdk.server.api.methods.MethodInvocationHandler;
import org.eclipse.milo.opcua.sdk.server.nodes.UaMethodNode;
import org.eclipse.milo.opcua.sdk.server.nodes.UaNode;
import org.eclipse.milo.opcua.sdk.server.nodes.UaObjectNode;
import org.eclipse.milo.opcua.sdk.server.nodes.UaVariableNode;
import org.eclipse.milo.opcua.sdk.server.nodes.factories.NodeFactory;
import org.eclipse.milo.opcua.sdk.server.util.SubscriptionModel;
import org.eclipse.milo.opcua.stack.core.Identifiers;
import org.eclipse.milo.opcua.stack.core.StatusCodes;
import org.eclipse.milo.opcua.stack.core.UaException;
import org.eclipse.milo.opcua.stack.core.types.builtin.DataValue;
import org.eclipse.milo.opcua.stack.core.types.builtin.DiagnosticInfo;
import org.eclipse.milo.opcua.stack.core.types.builtin.ExtensionObject;
import org.eclipse.milo.opcua.stack.core.types.builtin.LocalizedText;
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId;
import org.eclipse.milo.opcua.stack.core.types.builtin.QualifiedName;
import org.eclipse.milo.opcua.stack.core.types.builtin.StatusCode;
import org.eclipse.milo.opcua.stack.core.types.builtin.Variant;
import org.eclipse.milo.opcua.stack.core.types.structured.CallMethodResult;
import org.eclipse.milo.opcua.stack.core.types.structured.EUInformation;
import org.eclipse.milo.opcua.stack.core.types.structured.Range;
import org.eclipse.milo.opcua.stack.core.util.Tree;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Sample namespace with one PackML machine: an instance of PackMLBaseObjectType created from the type definition of
 * the official PackML nodeset with Milo's {@link NodeFactory}. The OPC UA methods are bound to a
 * {@link PackMLStateMachine} and a very small production simulation updates the Status and Admin variables.
 */
public class PackMLMachineNamespace extends ManagedNamespaceWithLifecycle {

    public static final String NAMESPACE_URI = "urn:comtel2000:opcua:packml-sample";

    private static final int MAX_INTERLOCKS = 16;
    private static final float DESIGN_SPEED = 600f; // units per minute

    private final Logger logger = LoggerFactory.getLogger(getClass());

    private final PackMLTypesNamespace types;
    private final SubscriptionModel subscriptionModel;
    private final ScheduledExecutorService scheduler;
    private final PackMLStateMachine stateMachine;
    private final String machineName;
    private final Random random = new Random();

    /** state objects and transitions of the PackML type definitions, by browse name */
    private final Map<String, NodeId> stateNodes = new HashMap<>();
    private final Map<PackMLState.Level, NodeId[]> availableStates = new EnumMap<>(PackMLState.Level.class);
    private final Map<PackMLState.Level, NodeId[]> availableTransitions = new EnumMap<>(PackMLState.Level.class);

    private UaObjectNode machine;
    private UaObjectNode baseSm;
    private UaObjectNode machineSm;
    private UaObjectNode executeSm;
    private UaObjectNode status;
    private UaObjectNode admin;

    private final boolean[] interlocks = new boolean[MAX_INTERLOCKS];
    private float machSpeed = 300f;
    private float curMachSpeed;
    private double processed;
    private int processedAcc;
    private int defective;
    private int defectiveAcc;
    private long stateEnteredAt = System.currentTimeMillis();
    private long resetAt = System.currentTimeMillis();
    private final long[] modeEnteredAt = new long[UnitMode.values().length];
    private final long[] modeCumulative = new long[UnitMode.values().length];
    private ScheduledFuture<?> simulation;

    public PackMLMachineNamespace(OpcUaServer server, PackMLTypesNamespace types, ScheduledExecutorService scheduler,
                                  String machineName, long actingStateDuration) {
        super(server, NAMESPACE_URI);
        this.types = types;
        this.scheduler = scheduler;
        this.machineName = machineName;
        this.stateMachine = new PackMLStateMachine(scheduler, actingStateDuration, PackMLState.STOPPED);
        this.subscriptionModel = new SubscriptionModel(server, this);
        getLifecycleManager().addLifecycle(subscriptionModel);
        getLifecycleManager().addStartupTask(this::createMachine);
        getLifecycleManager().addShutdownTask(() -> {
            if (simulation != null) {
                simulation.cancel(false);
            }
        });
    }

    public PackMLStateMachine getStateMachine() {
        return stateMachine;
    }

    public NodeId getMachineNodeId() {
        return machine.getNodeId();
    }

    // ------------------------------------------------------------------------------------------ address space

    private void createMachine() {
        collectTypeStates();

        NodeId machineId = new NodeId(getNamespaceIndex(), machineName);
        Tree<UaNode> tree;
        try {
            tree = getNodeFactory().createNodeTree(machineId, types.id(PackMLTypesNamespace.PACKML_BASE_OBJECT_TYPE),
                new NodeFactory.InstantiationCallback() {
                    @Override
                    public boolean includeOptionalNode(NodeId typeDefinitionId, QualifiedName browseName) {
                        // Optional state objects of the type (e.g. "Cleared") are part of the type definition only.
                        if (Identifiers.StateType.equals(typeDefinitionId)) {
                            return false;
                        }
                        // 2-dimensional arrays [mode, state] are not supported by the Milo 0.6 encoder
                        String n = browseName.getName();
                        return !"StateCurrentTime".equals(n) && !"StateCumulativeTime".equals(n)
                            && !"InstrumentRange".equals(n);
                    }
                });
        } catch (UaException e) {
            throw new IllegalStateException("failed to instantiate PackMLBaseObjectType", e);
        }
        removeOrphans(tree, false);

        machine = (UaObjectNode) tree.getValue();
        machine.setBrowseName(new QualifiedName(getNamespaceIndex(), machineName));
        machine.setDisplayName(LocalizedText.english(machineName));
        machine.setDescription(LocalizedText.english("PackML sample machine (OPC 30050 PackMLBaseObjectType)"));
        machine.addReference(new Reference(machine.getNodeId(), Identifiers.Organizes,
            Identifiers.ObjectsFolder.expanded(), false));

        baseSm = object(machine, "BaseStateMachine");
        machineSm = object(baseSm, "MachineState");
        executeSm = object(machineSm, "ExecuteState");
        status = object(machine, "Status");
        admin = object(machine, "Admin");

        initVariables();
        bindMethods();

        stateMachine.addListener(new PackMLStateMachine.Listener() {
            @Override
            public void onStateChanged(PackMLState from, PackMLState to, PackMLCommand cause) {
                onState(from, to, cause);
            }

            @Override
            public void onUnitModeChanged(UnitMode from, UnitMode to) {
                onMode(from, to);
            }
        });
        updateStateVariables(stateMachine.getState());
        simulation = scheduler.scheduleAtFixedRate(this::simulate, 500, 500, TimeUnit.MILLISECONDS);
        logger.info("PackML machine '{}' created ({})", machineName, machineId);
    }

    /** Removes nodes created for children of optional instance declarations that were not instantiated. */
    private void removeOrphans(Tree<UaNode> tree, boolean parentMissing) {
        boolean missing = parentMissing || tree.getValue() == null;
        if (missing && tree.getValue() != null) {
            getNodeManager().removeNode(tree.getValue());
        }
        for (Tree<UaNode> child : tree.getChildren()) {
            removeOrphans(child, missing);
        }
    }

    private void collectTypeStates() {
        collectTypeStates(PackMLState.Level.BASE, PackMLTypesNamespace.PACKML_BASE_STATE_MACHINE_TYPE);
        collectTypeStates(PackMLState.Level.MACHINE, PackMLTypesNamespace.PACKML_MACHINE_STATE_MACHINE_TYPE);
        collectTypeStates(PackMLState.Level.EXECUTE, PackMLTypesNamespace.PACKML_EXECUTE_STATE_MACHINE_TYPE);
    }

    private void collectTypeStates(PackMLState.Level level, int typeId) {
        List<NodeId> states = new ArrayList<>();
        List<NodeId> transitions = new ArrayList<>();
        getServer().getAddressSpaceManager().getManagedReferences(types.id(typeId)).stream()
            .filter(r -> r.isForward() && Identifiers.HasComponent.equals(r.getReferenceTypeId()))
            .map(r -> getServer().getAddressSpaceManager().getManagedNode(r.getTargetNodeId()))
            .filter(Optional::isPresent).map(Optional::get)
            .filter(n -> n instanceof UaObjectNode)
            .forEach(n -> {
                UaObjectNode o = (UaObjectNode) n;
                NodeId td = o.getTypeDefinitionNode().getNodeId();
                if (Identifiers.StateType.equals(td)) {
                    states.add(o.getNodeId());
                    stateNodes.put(o.getBrowseName().getName(), o.getNodeId());
                } else if (Identifiers.TransitionType.equals(td)) {
                    transitions.add(o.getNodeId());
                }
            });
        availableStates.put(level, states.toArray(new NodeId[0]));
        availableTransitions.put(level, transitions.toArray(new NodeId[0]));
    }

    private void initVariables() {
        for (Map.Entry<PackMLState.Level, UaObjectNode> e : smByLevel().entrySet()) {
            set(variable(e.getValue(), "AvailableStates"), availableStates.get(e.getKey()));
            set(variable(e.getValue(), "AvailableTransitions"), availableTransitions.get(e.getKey()));
        }
        set(property(machine, "TagID"), machineName);

        // Status
        NodeId modeEnum = types.id(PackMLTypesNamespace.PRODUCTION_MAINTENANCE_MODE_ENUM);
        UaVariableNode unitModeCurrent = variable(status, "UnitModeCurrent");
        unitModeCurrent.setDataType(modeEnum);
        set(unitModeCurrent, stateMachine.getUnitMode().value());
        set(property(status, "UnitSupportedModes"), modeEnum);
        set(variable(status, "UnitModeRequested"), false);
        set(variable(status, "UnitModeChangeInProcess"), false);
        set(variable(status, "StateRequested"), 0);
        set(variable(status, "StateChangeInProcess"), false);
        set(variable(status, "MachSpeed"), machSpeed);
        set(variable(status, "CurMachSpeed"), 0f);
        set(property(variable(status, "MachSpeed"), "EURange"), new Range(0d, (double) DESIGN_SPEED));
        set(property(variable(status, "CurMachSpeed"), "EURange"), new Range(0d, (double) DESIGN_SPEED));
        // UNECE code "C94" (min-1): machine speed in units per minute
        EUInformation perMinute = new EUInformation("http://www.opcfoundation.org/UA/units/un/cefact", 4405556,
            LocalizedText.english("1/min"), LocalizedText.english("reciprocal minute"));
        set(property(variable(status, "MachSpeed"), "EngineeringUnits"), perMinute);
        set(property(variable(status, "CurMachSpeed"), "EngineeringUnits"), perMinute);
        set(variable(status, "EquipmentBlocked"), false);
        set(variable(status, "EquipmentStarved"), false);
        set(variable(status, "MaterialInterlocked"), false);
        set(variable(status, "MaterialInterlock"), boxed(interlocks));
        set(variable(status, "Parameter"), new ExtensionObject[0]);
        set(variable(status, "Product"), new ExtensionObject[0]);
        set(variable(status, "RemoteParameter"), new ExtensionObject[0]);

        // Admin
        set(variable(admin, "MachDesignSpeed"), DESIGN_SPEED);
        set(variable(admin, "AccTimeSinceReset"), 0);
        set(variable(admin, "Alarm"), new ExtensionObject[0]);
        set(variable(admin, "AlarmExtent"), 0);
        set(variable(admin, "AlarmHistory"), new ExtensionObject[0]);
        set(variable(admin, "AlarmHistoryExtent"), 0);
        set(variable(admin, "Warning"), new ExtensionObject[0]);
        set(variable(admin, "WarningExtent"), 0);
        set(variable(admin, "StopReasonExtent"), 0);
        set(variable(admin, "Parameter"), new ExtensionObject[0]);
        long now = System.currentTimeMillis();
        modeEnteredAt[stateMachine.getUnitMode().value()] = now;
        updateAdminCounters(now);
    }

    private void bindMethods() {
        // BaseStateMachine: Abort, Clear / MachineState: Stop, Reset / ExecuteState: Start, Hold, ...
        bindCommand(baseSm, PackMLCommand.ABORT, PackMLCommand.CLEAR);
        bindCommand(machineSm, PackMLCommand.STOP, PackMLCommand.RESET);
        bindCommand(executeSm, PackMLCommand.START, PackMLCommand.HOLD, PackMLCommand.UNHOLD,
            PackMLCommand.SUSPEND, PackMLCommand.UNSUSPEND, PackMLCommand.RESET, PackMLCommand.TO_COMPLETE);

        bind(machine, "SetUnitMode", in -> {
            int mode = arg(in, 0, Integer.class);
            UnitMode m;
            try {
                m = UnitMode.of(mode);
            } catch (IllegalArgumentException e) {
                throw new UaException(StatusCodes.Bad_OutOfRange, e.getMessage());
            }
            try {
                stateMachine.setUnitMode(m);
            } catch (InvalidStateException e) {
                throw new UaException(StatusCodes.Bad_InvalidState, e.getMessage());
            }
        });
        bind(machine, "SetMachSpeed", in -> {
            float speed = arg(in, 0, Float.class);
            if (speed < 0 || speed > DESIGN_SPEED) {
                throw new UaException(StatusCodes.Bad_OutOfRange, "speed must be within 0.." + DESIGN_SPEED);
            }
            machSpeed = speed;
            set(variable(status, "MachSpeed"), speed);
        });
        bind(machine, "SetParameter", in -> set(variable(status, "Parameter"), structArray(in)));
        bind(machine, "SetProduct", in -> set(variable(status, "Product"), structArray(in)));
        bind(machine, "SetInterlock", in -> {
            int id = arg(in, 0, Integer.class);
            boolean state = arg(in, 1, Boolean.class);
            if (id < 0 || id >= MAX_INTERLOCKS) {
                throw new UaException(StatusCodes.Bad_OutOfRange, "InterlockId must be within 0.." + (MAX_INTERLOCKS - 1));
            }
            setInterlock(id, state);
        });
        bind(machine, "RemoteCommand", in -> {
            ExtensionObject[] cmds = structArray(in);
            set(variable(status, "RemoteParameter"), cmds);
            for (ExtensionObject xo : cmds) {
                int[] remote;
                try {
                    remote = PackMLStructs.remoteInterface(xo);
                } catch (RuntimeException e) {
                    throw new UaException(StatusCodes.Bad_InvalidArgument, e.getMessage());
                }
                if (remote[1] != 0) {
                    try {
                        command(PackMLCommand.ofNumber(remote[1]));
                    } catch (IllegalArgumentException e) {
                        throw new UaException(StatusCodes.Bad_InvalidArgument, e.getMessage());
                    }
                }
            }
        });
    }

    private void bindCommand(UaObjectNode sm, PackMLCommand... commands) {
        for (PackMLCommand c : commands) {
            // Start has an optional Parameter[] input argument, it is stored in Status.Parameter
            bind(sm, c.getBrowseName(), in -> {
                if (c == PackMLCommand.START && in.length > 0 && in[0].getValue() instanceof ExtensionObject[]) {
                    set(variable(status, "Parameter"), (ExtensionObject[]) in[0].getValue());
                }
                command(c);
            });
        }
    }

    private void command(PackMLCommand c) throws UaException {
        if (c == PackMLCommand.START && anyInterlock()) {
            throw new UaException(StatusCodes.Bad_InvalidState, "material interlocked");
        }
        try {
            stateMachine.execute(c);
        } catch (InvalidStateException e) {
            throw new UaException(StatusCodes.Bad_InvalidState, e.getMessage());
        }
    }

    private interface Body {
        void call(Variant[] inputs) throws UaException;
    }

    private void bind(UaObjectNode parent, String methodName, Body body) {
        UaMethodNode method = method(parent, methodName);
        MethodInvocationHandler handler = (accessContext, request) -> {
            Variant[] in = request.getInputArguments() == null ? new Variant[0] : request.getInputArguments();
            try {
                body.call(in);
                return new CallMethodResult(StatusCode.GOOD, new StatusCode[0], new DiagnosticInfo[0], new Variant[0]);
            } catch (UaException e) {
                logger.info("{}.{} rejected: {}", parent.getBrowseName().getName(), methodName, e.getMessage());
                return new CallMethodResult(e.getStatusCode(), new StatusCode[0], new DiagnosticInfo[0],
                    new Variant[0]);
            }
        };
        method.setInvocationHandler(handler);
    }

    // ------------------------------------------------------------------------------------------ state handling

    private Map<PackMLState.Level, UaObjectNode> smByLevel() {
        Map<PackMLState.Level, UaObjectNode> m = new EnumMap<>(PackMLState.Level.class);
        m.put(PackMLState.Level.BASE, baseSm);
        m.put(PackMLState.Level.MACHINE, machineSm);
        m.put(PackMLState.Level.EXECUTE, executeSm);
        return m;
    }

    private void onState(PackMLState from, PackMLState to, PackMLCommand cause) {
        long now = System.currentTimeMillis();
        stateEnteredAt = now;
        if (cause != null) {
            set(variable(status, "StateRequested"), cause.getTarget().getNumber());
        }
        if (to == PackMLState.RESETTING) {
            // a new run starts: reset the current production counters
            processed = 0;
            defective = 0;
            resetAt = now;
        }
        updateStateVariables(to);
        if (to != PackMLState.SUSPENDING && to != PackMLState.SUSPENDED) {
            suspendedByInterlock = false;
        }
        // an interlock released while the machine was still Suspending: continue production right away
        if (to == PackMLState.SUSPENDED && suspendedByInterlock && !anyInterlock()) {
            suspendedByInterlock = false;
            scheduler.execute(() -> tryCommand(PackMLCommand.UNSUSPEND));
        }
    }

    /** true if the machine was suspended by an interlock (starved/blocked) and not by the Suspend command */
    private volatile boolean suspendedByInterlock;

    private void tryCommand(PackMLCommand c) {
        try {
            stateMachine.execute(c);
        } catch (InvalidStateException e) {
            logger.debug("{} ignored: {}", c, e.getMessage());
        }
    }

    private void setInterlock(int id, boolean state) {
        interlocks[id] = state;
        boolean any = anyInterlock();
        set(variable(status, "MaterialInterlock"), boxed(interlocks));
        set(variable(status, "MaterialInterlocked"), any);
        set(variable(status, "EquipmentStarved"), any);
        PackMLState s = stateMachine.getState();
        if (any && s == PackMLState.EXECUTE) {
            suspendedByInterlock = true;
            tryCommand(PackMLCommand.SUSPEND);
        } else if (!any && suspendedByInterlock && s == PackMLState.SUSPENDED) {
            suspendedByInterlock = false;
            tryCommand(PackMLCommand.UNSUSPEND);
        }
    }

    private boolean anyInterlock() {
        for (boolean b : interlocks) {
            if (b) {
                return true;
            }
        }
        return false;
    }

    private void onMode(UnitMode from, UnitMode to) {
        long now = System.currentTimeMillis();
        modeCumulative[from.value()] += now - modeEnteredAt[from.value()];
        modeEnteredAt[to.value()] = now;
        set(variable(status, "UnitModeCurrent"), to.value());
        updateAdminCounters(now);
    }

    /**
     * The flat PackML state is mapped onto the three nested state machines of the nodeset:
     * BaseStateMachine (Aborting, Aborted, Cleared) -> MachineState (Clearing, Stopping, Stopped, Running) ->
     * ExecuteState (all others). A sub state machine whose parent state is not active has no current state.
     */
    private void updateStateVariables(PackMLState state) {
        String base;
        String mach = null;
        String exec = null;
        switch (state.getLevel()) {
            case BASE:
                base = state.getBrowseName();
                break;
            case MACHINE:
                base = "Cleared";
                mach = state.getBrowseName();
                break;
            default:
                base = "Cleared";
                mach = "Running";
                exec = state.getBrowseName();
                break;
        }
        setCurrentState(baseSm, base);
        setCurrentState(machineSm, mach);
        setCurrentState(executeSm, exec);
        set(variable(status, "StateChangeInProcess"), state.isActingState() && state.next() != null);
    }

    private void setCurrentState(UaObjectNode sm, String stateName) {
        UaVariableNode current = variable(sm, "CurrentState");
        UaVariableNode id = property(current, "Id");
        if (stateName == null) {
            current.setValue(new DataValue(Variant.NULL_VALUE));
            id.setValue(new DataValue(Variant.NULL_VALUE));
        } else {
            current.setValue(new DataValue(new Variant(LocalizedText.english(stateName))));
            id.setValue(new DataValue(new Variant(stateNodes.get(stateName))));
        }
    }

    // ------------------------------------------------------------------------------------------ simulation

    private synchronized void simulate() {
        try {
            PackMLState s = stateMachine.getState();
            float target = s == PackMLState.EXECUTE ? machSpeed : 0f;
            // simple ramp: 25% of the remaining difference per cycle
            curMachSpeed += (target - curMachSpeed) * 0.25f;
            if (Math.abs(target - curMachSpeed) < 0.5f) {
                curMachSpeed = target;
            }
            set(variable(status, "CurMachSpeed"), curMachSpeed);
            if (curMachSpeed > 0) {
                double produced = curMachSpeed / 120.0; // per 500ms
                int before = (int) processed;
                processed += produced;
                int delta = (int) processed - before;
                processedAcc += delta;
                for (int i = 0; i < delta; i++) {
                    if (random.nextInt(100) == 0) {
                        defective++;
                        defectiveAcc++;
                    }
                }
            }
            updateAdminCounters(System.currentTimeMillis());
        } catch (RuntimeException e) {
            logger.warn("simulation failed", e);
        }
    }

    private void updateAdminCounters(long now) {
        NodeId enc = types.id(PackMLTypesNamespace.PACKML_COUNT_DATA_TYPE_BINARY_ENCODING);
        int good = (int) processed;
        set(variable(admin, "ProdProcessedCount"), new ExtensionObject[]{
            PackMLStructs.countDataType(enc, 1, "Processed", "pcs", good, processedAcc)});
        set(variable(admin, "ProdDefectiveCount"), new ExtensionObject[]{
            PackMLStructs.countDataType(enc, 1, "Defective", "pcs", defective, defectiveAcc)});
        set(variable(admin, "ProdConsumedCount"), new ExtensionObject[]{
            PackMLStructs.countDataType(enc, 1, "Material", "pcs", good + defective, processedAcc + defectiveAcc)});
        set(variable(admin, "AccTimeSinceReset"), (int) ((now - resetAt) / 1000));

        int mode = stateMachine.getUnitMode().value();
        Integer[] current = new Integer[modeEnteredAt.length];
        Integer[] cumulative = new Integer[modeEnteredAt.length];
        for (int i = 0; i < current.length; i++) {
            long cur = i == mode ? now - modeEnteredAt[i] : 0;
            current[i] = (int) (cur / 1000);
            cumulative[i] = (int) ((modeCumulative[i] + cur) / 1000);
        }
        set(variable(admin, "ModeCurrentTime"), current);
        set(variable(admin, "ModeCumulativeTime"), cumulative);
    }

    // ------------------------------------------------------------------------------------------ helpers

    private static Boolean[] boxed(boolean[] a) {
        Boolean[] b = new Boolean[a.length];
        for (int i = 0; i < a.length; i++) {
            b[i] = a[i];
        }
        return b;
    }

    @SuppressWarnings("unchecked")
    private static <T> T arg(Variant[] in, int index, Class<T> type) throws UaException {
        if (in.length <= index) {
            throw new UaException(StatusCodes.Bad_ArgumentsMissing);
        }
        Object v = in[index].getValue();
        if (!type.isInstance(v)) {
            throw new UaException(StatusCodes.Bad_TypeMismatch,
                "argument " + index + " must be " + type.getSimpleName());
        }
        return (T) v;
    }

    private static ExtensionObject[] structArray(Variant[] in) throws UaException {
        if (in.length == 0 || in[0].getValue() == null) {
            return new ExtensionObject[0];
        }
        Object v = in[0].getValue();
        if (v instanceof ExtensionObject) {
            return new ExtensionObject[]{(ExtensionObject) v};
        }
        if (v instanceof ExtensionObject[]) {
            return (ExtensionObject[]) v;
        }
        throw new UaException(StatusCodes.Bad_TypeMismatch, "structure array expected");
    }

    private static void set(UaVariableNode node, Object value) {
        if (node != null) {
            node.setValue(new DataValue(new Variant(value)));
        }
    }

    private UaNode child(UaNode parent, String name) {
        return parent.getReferences().stream()
            .filter(Reference::isForward)
            .filter(r -> r.subtypeOf(Identifiers.HierarchicalReferences, getServer().getReferenceTypes()))
            .map(r -> getServer().getAddressSpaceManager().getManagedNode(r.getTargetNodeId()))
            .filter(Optional::isPresent).map(Optional::get)
            .filter(n -> n.getBrowseName().getName().equals(name))
            .findFirst()
            .orElseThrow(() -> new IllegalStateException(parent.getBrowseName().getName() + "/" + name + " not found"));
    }

    private UaObjectNode object(UaNode parent, String name) {
        return (UaObjectNode) child(parent, name);
    }

    private UaVariableNode variable(UaNode parent, String name) {
        return (UaVariableNode) child(parent, name);
    }

    private UaVariableNode property(UaNode parent, String name) {
        return (UaVariableNode) child(parent, name);
    }

    private UaMethodNode method(UaNode parent, String name) {
        return (UaMethodNode) child(parent, name);
    }

    @Override
    public void onDataItemsCreated(List<DataItem> dataItems) {
        subscriptionModel.onDataItemsCreated(dataItems);
    }

    @Override
    public void onDataItemsModified(List<DataItem> dataItems) {
        subscriptionModel.onDataItemsModified(dataItems);
    }

    @Override
    public void onDataItemsDeleted(List<DataItem> dataItems) {
        subscriptionModel.onDataItemsDeleted(dataItems);
    }

    @Override
    public void onMonitoringModeChanged(List<MonitoredItem> monitoredItems) {
        subscriptionModel.onMonitoringModeChanged(monitoredItems);
    }
}
