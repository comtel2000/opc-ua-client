package org.comtel2000.opcua.packml;

import static org.eclipse.milo.opcua.sdk.server.api.config.OpcUaServerConfig.USER_TOKEN_POLICY_ANONYMOUS;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import org.eclipse.milo.opcua.sdk.server.OpcUaServer;
import org.eclipse.milo.opcua.sdk.server.api.config.OpcUaServerConfig;
import org.eclipse.milo.opcua.stack.core.security.DefaultCertificateManager;
import org.eclipse.milo.opcua.stack.core.security.SecurityPolicy;
import org.eclipse.milo.opcua.stack.core.transport.TransportProfile;
import org.eclipse.milo.opcua.stack.core.types.builtin.DateTime;
import org.eclipse.milo.opcua.stack.core.types.builtin.LocalizedText;
import org.eclipse.milo.opcua.stack.core.types.enumerated.MessageSecurityMode;
import org.eclipse.milo.opcua.stack.core.types.structured.BuildInfo;
import org.eclipse.milo.opcua.stack.core.util.NonceUtil;
import org.eclipse.milo.opcua.stack.server.EndpointConfiguration;
import org.eclipse.milo.opcua.sdk.server.util.HostnameUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * OPC UA sample server providing a PackML (OPC 30050 / ISA-TR88.00.02) machine.
 * <p>
 * Endpoint: {@code opc.tcp://<host>:4840/packml} (SecurityPolicy None, anonymous). Options (system properties):
 * {@code -Dpackml.port=4840}, {@code -Dpackml.machine=FillingMachine},
 * {@code -Dpackml.actingStateMs=2000} (duration of acting states such as Starting or Stopping).
 */
public class PackMLServer {

    private static final Logger LOGGER = LoggerFactory.getLogger(PackMLServer.class);

    public static final String PATH = "/packml";

    private final OpcUaServer server;
    private final PackMLTypesNamespace typesNamespace;
    private final PackMLMachineNamespace machineNamespace;
    private final ScheduledExecutorService scheduler;
    private final int port;

    public PackMLServer(int port, String machineName, long actingStateDuration) {
        this.port = port;
        Set<EndpointConfiguration> endpoints = new LinkedHashSet<>();
        Set<String> hostnames = new LinkedHashSet<>();
        hostnames.add("localhost");
        hostnames.add(HostnameUtil.getHostname());
        for (String hostname : hostnames) {
            endpoints.add(EndpointConfiguration.newBuilder()
                .setBindAddress("0.0.0.0")
                .setBindPort(port)
                .setHostname(hostname)
                .setPath(PATH)
                .setSecurityPolicy(SecurityPolicy.None)
                .setSecurityMode(MessageSecurityMode.None)
                .setTransportProfile(TransportProfile.TCP_UASC_UABINARY)
                .addTokenPolicies(USER_TOKEN_POLICY_ANONYMOUS)
                .build());
        }

        OpcUaServerConfig config = OpcUaServerConfig.builder()
            .setApplicationUri("urn:comtel2000:opcua:packml-sample-server")
            .setApplicationName(LocalizedText.english("comtel2000 PackML Sample Server"))
            .setProductUri("urn:comtel2000:opcua:packml-sample-server")
            .setBuildInfo(new BuildInfo("urn:comtel2000:opcua:packml-sample-server", "comtel2000",
                "PackML Sample Server", OpcUaServer.SDK_VERSION, "", DateTime.now()))
            .setCertificateManager(new DefaultCertificateManager())
            .setEndpoints(endpoints)
            .build();

        server = new OpcUaServer(config);
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "packml-machine");
            t.setDaemon(true);
            return t;
        });
        typesNamespace = new PackMLTypesNamespace(server);
        machineNamespace = new PackMLMachineNamespace(server, typesNamespace, scheduler, machineName,
            actingStateDuration);
    }

    public CompletableFuture<OpcUaServer> startup() {
        // the PackML types must exist before the machine is instantiated from them
        typesNamespace.startup();
        machineNamespace.startup();
        return server.startup();
    }

    public CompletableFuture<OpcUaServer> shutdown() {
        machineNamespace.shutdown();
        typesNamespace.shutdown();
        scheduler.shutdownNow();
        return server.shutdown();
    }

    public OpcUaServer getServer() {
        return server;
    }

    public PackMLMachineNamespace getMachineNamespace() {
        return machineNamespace;
    }

    public String getEndpointUrl() {
        return "opc.tcp://localhost:" + port + PATH;
    }

    public static void main(String[] args) throws Exception {
        NonceUtil.blockUntilSecureRandomSeeded();
        int port = Integer.getInteger("packml.port", 4840);
        String machine = System.getProperty("packml.machine", "FillingMachine");
        long acting = Long.getLong("packml.actingStateMs", 2000L);

        PackMLServer server = new PackMLServer(port, machine, acting);
        server.startup().get();
        LOGGER.info("PackML sample server running at {}", server.getEndpointUrl());

        CompletableFuture<Void> future = new CompletableFuture<>();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.shutdown();
            future.complete(null);
        }));
        future.get();
    }
}
