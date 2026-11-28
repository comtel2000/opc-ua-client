package org.comtel2000.opcua.packml;

import static org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.uint;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.net.ServerSocket;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.eclipse.milo.opcua.sdk.client.OpcUaClient;
import org.eclipse.milo.opcua.stack.core.Identifiers;
import org.eclipse.milo.opcua.stack.core.StatusCodes;
import org.eclipse.milo.opcua.stack.core.types.builtin.DataValue;
import org.eclipse.milo.opcua.stack.core.types.builtin.ExtensionObject;
import org.eclipse.milo.opcua.stack.core.types.builtin.LocalizedText;
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId;
import org.eclipse.milo.opcua.stack.core.types.builtin.StatusCode;
import org.eclipse.milo.opcua.stack.core.types.builtin.Variant;
import org.eclipse.milo.opcua.stack.core.types.enumerated.BrowseDirection;
import org.eclipse.milo.opcua.stack.core.types.enumerated.BrowseResultMask;
import org.eclipse.milo.opcua.stack.core.types.enumerated.NodeClass;
import org.eclipse.milo.opcua.stack.core.types.enumerated.TimestampsToReturn;
import org.eclipse.milo.opcua.stack.core.types.structured.BrowseDescription;
import org.eclipse.milo.opcua.stack.core.types.structured.BrowseResult;
import org.eclipse.milo.opcua.stack.core.types.structured.CallMethodRequest;
import org.eclipse.milo.opcua.stack.core.types.structured.CallMethodResult;
import org.eclipse.milo.opcua.stack.core.types.structured.ReferenceDescription;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Drives the PackML machine through the ISA-88 state model with a Milo client, using browse names only (the way a
 * generic PackML client would do it).
 */
public class PackMLServerTest {

    private static final long ACTING_MS = 100;

    private static PackMLServer server;
    private static OpcUaClient client;
    private static int packmlNs;

    private static NodeId machine;
    private static NodeId baseSm;
    private static NodeId machineSm;
    private static NodeId executeSm;
    private static NodeId status;
    private static NodeId admin;

    @BeforeClass
    public static void start() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        server = new PackMLServer(port, "TestMachine", ACTING_MS);
        server.startup().get(10, TimeUnit.SECONDS);
        client = OpcUaClient.create(server.getEndpointUrl());
        client.connect().get(10, TimeUnit.SECONDS);
        packmlNs = client.getNamespaceTable().getIndex(PackMLTypesNamespace.NAMESPACE_URI).intValue();

        machine = child(Identifiers.ObjectsFolder, "TestMachine");
        baseSm = child(machine, "BaseStateMachine");
        machineSm = child(baseSm, "MachineState");
        executeSm = child(machineSm, "ExecuteState");
        status = child(machine, "Status");
        admin = child(machine, "Admin");
    }

    @AfterClass
    public static void stop() throws Exception {
        if (client != null) {
            client.disconnect().get();
        }
        if (server != null) {
            server.shutdown().get();
        }
    }

    @Test
    public void machineIsInstanceOfPackMLBaseObjectType() throws Exception {
        NodeId expected = new NodeId(packmlNs, PackMLTypesNamespace.PACKML_BASE_OBJECT_TYPE);
        assertEquals(expected, typeDefinition(machine));
        assertEquals(new NodeId(packmlNs, PackMLTypesNamespace.PACKML_BASE_STATE_MACHINE_TYPE),
            typeDefinition(baseSm));
        assertEquals(new NodeId(packmlNs, PackMLTypesNamespace.PACKML_MACHINE_STATE_MACHINE_TYPE),
            typeDefinition(machineSm));
        assertEquals(new NodeId(packmlNs, PackMLTypesNamespace.PACKML_EXECUTE_STATE_MACHINE_TYPE),
            typeDefinition(executeSm));
        assertEquals("TR88.00.02-2015", read(child(machine, "PackMLVersion")).getValue().getValue());
        // mandatory members of the type
        for (String m : Arrays.asList("SetUnitMode", "SetMachSpeed", "SetParameter", "SetProduct")) {
            assertNotNull(child(machine, m));
        }
        for (String m : Arrays.asList("UnitModeCurrent", "UnitSupportedModes", "MachSpeed", "CurMachSpeed",
            "EquipmentBlocked", "EquipmentStarved")) {
            assertNotNull(child(status, m));
        }
        NodeId[] states = (NodeId[]) read(child(executeSm, "AvailableStates")).getValue().getValue();
        assertEquals(12, states.length);
    }

    @Test
    public void fullCycle() throws Exception {
        reach("Stopped");
        assertState(null, null);

        // invalid command in Stopped
        assertEquals(StatusCodes.Bad_InvalidState, call(executeSm, "Start").getValue());

        assertTrue(call(machineSm, "Reset").isGood()); // Stopped -> Resetting -> Idle
        reach("Idle");
        assertEquals("Running", text(machineSm));
        assertEquals("Cleared", text(baseSm));

        assertTrue(call(executeSm, "Start", new Variant(new ExtensionObject[0])).isGood());
        reach("Execute");

        assertTrue(call(executeSm, "Hold").isGood());
        reach("Held");
        assertTrue(call(executeSm, "Unhold").isGood());
        reach("Execute");

        assertTrue(call(executeSm, "Suspend").isGood());
        reach("Suspended");
        assertTrue(call(executeSm, "Unsuspend").isGood());
        reach("Execute");

        assertTrue(call(executeSm, "ToComplete").isGood());
        reach("Complete");
        assertTrue(call(executeSm, "Reset").isGood());
        reach("Idle");

        assertTrue(call(machineSm, "Stop").isGood());
        reach("Stopped");

        assertTrue(call(baseSm, "Abort").isGood());
        reach("Aborted");
        assertEquals("Aborted", text(baseSm));
        assertNull(read(child(machineSm, "CurrentState")).getValue().getValue());
        assertTrue(call(baseSm, "Clear").isGood());
        reach("Stopped");
    }

    @Test
    public void interlockSuspendsAndResumes() throws Exception {
        startToExecute();
        assertTrue(call(machine, "SetInterlock", new Variant(3), new Variant(true)).isGood());
        reach("Suspended");
        assertEquals(Boolean.TRUE, read(child(status, "MaterialInterlocked")).getValue().getValue());
        assertTrue(call(machine, "SetInterlock", new Variant(3), new Variant(false)).isGood());
        reach("Execute");
        stopMachine();
    }

    @Test
    public void unitModeAndSpeed() throws Exception {
        reach("Stopped");
        NodeId unitModeCurrent = child(status, "UnitModeCurrent");
        assertEquals(1, read(unitModeCurrent).getValue().getValue());
        assertEquals(StatusCodes.Bad_OutOfRange, call(machine, "SetUnitMode", new Variant(7)).getValue());
        assertTrue(call(machine, "SetUnitMode", new Variant(2)).isGood());
        assertEquals(2, read(unitModeCurrent).getValue().getValue());
        assertTrue(call(machine, "SetUnitMode", new Variant(1)).isGood());

        assertTrue(call(machine, "SetMachSpeed", new Variant(120f)).isGood());
        assertEquals(120f, read(child(status, "MachSpeed")).getValue().getValue());
        assertEquals(StatusCodes.Bad_OutOfRange, call(machine, "SetMachSpeed", new Variant(1e6f)).getValue());

        startToExecute();
        assertEquals(StatusCodes.Bad_InvalidState, call(machine, "SetUnitMode", new Variant(3)).getValue());
        // production counters are running
        Thread.sleep(1500);
        ExtensionObject[] counts = (ExtensionObject[]) read(child(admin, "ProdProcessedCount")).getValue().getValue();
        assertEquals(1, counts.length);
        stopMachine();
    }

    @Test
    public void remoteCommand() throws Exception {
        reach("Stopped");
        // PackMLRemoteInterfaceDataType {Number=1, ControlCmdNumber=1 (Reset), CmdValue=0, Parameter=[]}
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(16).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.putInt(1).putInt(PackMLCommand.RESET.getCommandNumber()).putInt(0).putInt(0);
        ExtensionObject reset = new ExtensionObject(
            org.eclipse.milo.opcua.stack.core.types.builtin.ByteString.of(b.array()), new NodeId(packmlNs, 83));
        assertTrue(call(machine, "RemoteCommand", new Variant(new ExtensionObject[]{reset})).isGood());
        reach("Idle");
        stopMachine();
    }

    // ---------------------------------------------------------------------------------------------- helpers

    private void startToExecute() throws Exception {
        reach("Stopped");
        assertTrue(call(machineSm, "Reset").isGood());
        reach("Idle");
        assertTrue(call(executeSm, "Start", new Variant(new ExtensionObject[0])).isGood());
        reach("Execute");
    }

    private void stopMachine() throws Exception {
        assertTrue(call(machineSm, "Stop").isGood());
        reach("Stopped");
    }

    /** Waits until the flat PackML state (the innermost active CurrentState) is {@code state}. */
    private static void reach(String state) throws Exception {
        long end = System.currentTimeMillis() + 20 * ACTING_MS + 2000;
        String current = null;
        while (System.currentTimeMillis() < end) {
            current = flatState();
            if (state.equals(current)) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("expected state " + state + " but was " + current);
    }

    private static String flatState() throws Exception {
        String exec = text(executeSm);
        if (exec != null) {
            return exec;
        }
        String mach = text(machineSm);
        return mach != null ? mach : text(baseSm);
    }

    private static void assertState(String mach, String exec) throws Exception {
        if (mach != null) {
            assertEquals(mach, text(machineSm));
        }
        assertEquals(exec, text(executeSm));
    }

    private static String text(NodeId sm) throws Exception {
        Object v = read(child(sm, "CurrentState")).getValue().getValue();
        return v == null ? null : ((LocalizedText) v).getText();
    }

    private static StatusCode call(NodeId object, String method, Variant... args) throws Exception {
        CallMethodResult r = client.call(new CallMethodRequest(object, child(object, method), args)).get();
        return r.getStatusCode();
    }

    private static DataValue read(NodeId nodeId) throws Exception {
        return client.readValue(0, TimestampsToReturn.Both, nodeId).get();
    }

    private static List<ReferenceDescription> browse(NodeId nodeId, NodeId referenceType) throws Exception {
        BrowseResult r = client.browse(new BrowseDescription(nodeId, BrowseDirection.Forward, referenceType, true,
            uint(NodeClass.Object.getValue() | NodeClass.Variable.getValue() | NodeClass.Method.getValue()
                | NodeClass.ObjectType.getValue()),
            uint(BrowseResultMask.All.getValue()))).get();
        return r.getReferences() == null ? Arrays.asList() : Arrays.asList(r.getReferences());
    }

    private static NodeId child(NodeId parent, String name) throws Exception {
        return browse(parent, Identifiers.HierarchicalReferences).stream()
            .filter(r -> r.getBrowseName().getName().equals(name))
            .findFirst()
            .flatMap(r -> r.getNodeId().toNodeId(client.getNamespaceTable()))
            .orElseThrow(() -> new AssertionError(name + " not found below " + parent));
    }

    private static NodeId typeDefinition(NodeId nodeId) throws Exception {
        return browse(nodeId, Identifiers.HasTypeDefinition).get(0).getNodeId()
            .toNodeId(client.getNamespaceTable()).get();
    }
}
