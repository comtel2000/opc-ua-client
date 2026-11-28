package org.comtel2000.opcua.packml;

import java.io.InputStream;
import java.util.List;

import org.comtel2000.opcua.packml.nodeset.NodeSetLoader;
import org.eclipse.milo.opcua.sdk.server.OpcUaServer;
import org.eclipse.milo.opcua.sdk.server.api.DataItem;
import org.eclipse.milo.opcua.sdk.server.api.ManagedNamespaceWithLifecycle;
import org.eclipse.milo.opcua.sdk.server.api.MonitoredItem;
import org.eclipse.milo.opcua.sdk.server.util.SubscriptionModel;
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId;

/**
 * Namespace {@value #NAMESPACE_URI} holding the type definitions of the official OPC UA PackML companion
 * specification (OPC 30050), loaded unchanged from {@code Opc.Ua.PackML.NodeSet2.xml} of
 * https://github.com/OPCFoundation/UA-Nodeset/tree/latest/PackML
 */
public class PackMLTypesNamespace extends ManagedNamespaceWithLifecycle {

    public static final String NAMESPACE_URI = "http://opcfoundation.org/UA/PackML/";
    public static final String NODESET = "/nodesets/Opc.Ua.PackML.NodeSet2.xml";

    // well known NodeIds of the PackML nodeset (numeric identifiers as published in the nodeset)
    public static final int PACKML_BASE_OBJECT_TYPE = 6;
    public static final int PACKML_BASE_STATE_MACHINE_TYPE = 3;
    public static final int PACKML_MACHINE_STATE_MACHINE_TYPE = 2;
    public static final int PACKML_EXECUTE_STATE_MACHINE_TYPE = 1;
    public static final int PRODUCTION_MAINTENANCE_MODE_ENUM = 11;
    public static final int PACKML_COUNT_DATA_TYPE_BINARY_ENCODING = 69;

    private final SubscriptionModel subscriptionModel;

    public PackMLTypesNamespace(OpcUaServer server) {
        super(server, NAMESPACE_URI);
        subscriptionModel = new SubscriptionModel(server, this);
        getLifecycleManager().addLifecycle(subscriptionModel);
        getLifecycleManager().addStartupTask(this::loadNodeSet);
    }

    private void loadNodeSet() {
        try (InputStream in = getClass().getResourceAsStream(NODESET)) {
            if (in == null) {
                throw new IllegalStateException("nodeset not found: " + NODESET);
            }
            new NodeSetLoader(getNodeContext(), getNodeManager()).load(in);
        } catch (Exception e) {
            throw new IllegalStateException("failed to load " + NODESET, e);
        }
    }

    public NodeId id(int identifier) {
        return new NodeId(getNamespaceIndex(), identifier);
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
