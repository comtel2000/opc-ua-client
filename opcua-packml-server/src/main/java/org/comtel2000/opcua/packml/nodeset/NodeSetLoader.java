package org.comtel2000.opcua.packml.nodeset;

import static org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.ubyte;
import static org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.uint;
import static org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.ulong;
import static org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.ushort;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.eclipse.milo.opcua.sdk.core.Reference;
import org.eclipse.milo.opcua.sdk.server.api.NodeManager;
import org.eclipse.milo.opcua.sdk.server.nodes.UaDataTypeNode;
import org.eclipse.milo.opcua.sdk.server.nodes.UaMethodNode;
import org.eclipse.milo.opcua.sdk.server.nodes.UaNode;
import org.eclipse.milo.opcua.sdk.server.nodes.UaNodeContext;
import org.eclipse.milo.opcua.sdk.server.nodes.UaObjectNode;
import org.eclipse.milo.opcua.sdk.server.nodes.UaObjectTypeNode;
import org.eclipse.milo.opcua.sdk.server.nodes.UaReferenceTypeNode;
import org.eclipse.milo.opcua.sdk.server.nodes.UaVariableNode;
import org.eclipse.milo.opcua.sdk.server.nodes.UaVariableTypeNode;
import org.eclipse.milo.opcua.sdk.server.nodes.factories.NodeFactory;
import org.eclipse.milo.opcua.stack.core.Identifiers;
import org.eclipse.milo.opcua.stack.core.NamespaceTable;
import org.eclipse.milo.opcua.stack.core.ReferenceType;
import org.eclipse.milo.opcua.stack.core.types.builtin.ByteString;
import org.eclipse.milo.opcua.stack.core.types.builtin.DataValue;
import org.eclipse.milo.opcua.stack.core.types.builtin.DateTime;
import org.eclipse.milo.opcua.stack.core.types.builtin.LocalizedText;
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId;
import org.eclipse.milo.opcua.stack.core.types.builtin.QualifiedName;
import org.eclipse.milo.opcua.stack.core.types.builtin.Variant;
import org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.UInteger;
import org.eclipse.milo.opcua.stack.core.types.structured.Argument;
import org.eclipse.milo.opcua.stack.core.types.structured.EUInformation;
import org.eclipse.milo.opcua.stack.core.types.structured.EnumValueType;
import org.eclipse.milo.opcua.stack.core.types.structured.Range;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * Minimal loader for OPC UA NodeSet2 XML files (OPC 10000-6, Annex F).
 * <p>
 * It creates all UAObjectType, UAVariableType, UADataType, UAReferenceType, UAObject, UAVariable and UAMethod nodes
 * of the file in the given {@link NodeManager} and adds their references. Namespace indexes used in the file are
 * remapped to the indexes of the server's {@link NamespaceTable}. Values are decoded for the built-in types used by
 * companion specifications (scalars, arrays, LocalizedText, NodeId, ByteString and the Argument, EnumValueType, Range
 * and EUInformation structures); other values are skipped with a debug message.
 */
public class NodeSetLoader {

    public static final String UANODESET_NS = "http://opcfoundation.org/UA/2011/03/UANodeSet.xsd";
    public static final String TYPES_NS = "http://opcfoundation.org/UA/2008/02/Types.xsd";

    private final Logger logger = LoggerFactory.getLogger(getClass());

    private final UaNodeContext context;
    private final NodeManager<UaNode> nodeManager;
    private final NamespaceTable namespaceTable;

    /** file namespace index -> server namespace index */
    private final Map<Integer, Integer> nsMap = new HashMap<>();
    private final Map<String, String> aliases = new HashMap<>();

    public NodeSetLoader(UaNodeContext context, NodeManager<UaNode> nodeManager) {
        this.context = context;
        this.nodeManager = nodeManager;
        this.namespaceTable = context.getNamespaceTable();
    }

    /**
     * Load a NodeSet2 file. All namespace URIs declared in the file must already be registered (e.g. by a
     * {@code ManagedNamespace}) or are registered on the fly.
     *
     * @return the number of nodes created
     */
    public int load(InputStream in) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        DocumentBuilder db = dbf.newDocumentBuilder();
        Document doc = db.parse(in);
        Element root = doc.getDocumentElement();

        nsMap.clear();
        aliases.clear();
        nsMap.put(0, 0);
        Element uris = child(root, UANODESET_NS, "NamespaceUris");
        if (uris != null) {
            int i = 1;
            for (Element uri : children(uris, UANODESET_NS, "Uri")) {
                String u = uri.getTextContent().trim();
                Integer index = namespaceTable.getIndex(u) != null ? namespaceTable.getIndex(u).intValue()
                    : namespaceTable.addUri(u).intValue();
                nsMap.put(i++, index);
            }
        }
        Element al = child(root, UANODESET_NS, "Aliases");
        if (al != null) {
            for (Element a : children(al, UANODESET_NS, "Alias")) {
                aliases.put(a.getAttribute("Alias"), a.getTextContent().trim());
            }
        }

        Set<Reference> references = new LinkedHashSet<>();
        List<NodeId> typeIds = new ArrayList<>();
        int count = 0;
        for (Element e : children(root, UANODESET_NS, null)) {
            UaNode node = createNode(e);
            if (node == null) {
                continue;
            }
            nodeManager.addNode(node);
            count++;
            if (node instanceof UaObjectTypeNode || node instanceof UaVariableTypeNode) {
                typeIds.add(node.getNodeId());
            }
            Element refs = child(e, UANODESET_NS, "References");
            if (refs != null) {
                for (Element r : children(refs, UANODESET_NS, "Reference")) {
                    NodeId type = nodeId(r.getAttribute("ReferenceType"));
                    NodeId target = nodeId(r.getTextContent().trim());
                    boolean forward = !"false".equalsIgnoreCase(r.getAttribute("IsForward"));
                    // normalize to forward references, so both directions declared in the file collapse into one
                    references.add(forward ? new Reference(node.getNodeId(), type, target.expanded(), true)
                        : new Reference(target, type, node.getNodeId().expanded(), true));
                }
            }
        }
        // adds the forward reference and its inverse
        registerReferenceTypes(references);
        references.forEach(r -> nodeManager.addReferences(r, namespaceTable));
        typeIds.forEach(NodeFactory::invalidateCachedIdh);
        logger.info("loaded {} nodes and {} references", count, references.size());
        return count;
    }

    /**
     * Milo resolves reference type hierarchies (e.g. "is HasInterlock a HierarchicalReference?") with the server's
     * reference type registry, so new reference types of the nodeset are registered there.
     */
    private void registerReferenceTypes(Set<Reference> references) {
        Map<NodeId, ReferenceType> registry = context.getServer().getReferenceTypes();
        for (Reference r : references) {
            if (!Identifiers.HasSubtype.equals(r.getReferenceTypeId())) {
                continue;
            }
            NodeId subtype = r.getTargetNodeId().toNodeId(namespaceTable).orElse(null);
            UaNode node = subtype == null ? null : nodeManager.get(subtype);
            if (node instanceof UaReferenceTypeNode) {
                UaReferenceTypeNode rt = (UaReferenceTypeNode) node;
                NodeId superType = r.getSourceNodeId();
                registry.put(subtype, new ReferenceType() {
                    @Override
                    public NodeId getNodeId() {
                        return subtype;
                    }

                    @Override
                    public QualifiedName getBrowseName() {
                        return rt.getBrowseName();
                    }

                    @Override
                    public Optional<String> getInverseName() {
                        return Optional.ofNullable(rt.getInverseName()).map(LocalizedText::getText);
                    }

                    @Override
                    public boolean isSymmetric() {
                        return Boolean.TRUE.equals(rt.getSymmetric());
                    }

                    @Override
                    public boolean isAbstract() {
                        return Boolean.TRUE.equals(rt.getIsAbstract());
                    }

                    @Override
                    public Optional<NodeId> getSuperTypeId() {
                        return Optional.of(superType);
                    }
                });
            }
        }
    }

    private UaNode createNode(Element e) {
        String tag = e.getLocalName();
        if (!tag.startsWith("UA")) {
            return null;
        }
        NodeId nodeId = nodeId(e.getAttribute("NodeId"));
        QualifiedName browseName = qualifiedName(e.getAttribute("BrowseName"));
        LocalizedText displayName = localizedText(child(e, UANODESET_NS, "DisplayName"), browseName.getName());
        LocalizedText description = localizedText(child(e, UANODESET_NS, "Description"), null);
        UInteger writeMask = uint(intAttr(e, "WriteMask", 0));
        UInteger userWriteMask = uint(intAttr(e, "UserWriteMask", 0));
        boolean isAbstract = boolAttr(e, "IsAbstract", false);

        switch (tag) {
            case "UAObjectType":
                return new UaObjectTypeNode(context, nodeId, browseName, displayName, description, writeMask,
                    userWriteMask, isAbstract);
            case "UAVariableType": {
                UaVariableTypeNode n = new UaVariableTypeNode(context, nodeId, browseName, displayName, description,
                    writeMask, userWriteMask, value(e), dataType(e), intAttr(e, "ValueRank", -1),
                    arrayDimensions(e), isAbstract);
                return n;
            }
            case "UADataType":
                return new UaDataTypeNode(context, nodeId, browseName, displayName, description, writeMask,
                    userWriteMask, isAbstract);
            case "UAReferenceType":
                return new UaReferenceTypeNode(context, nodeId, browseName, displayName, description, writeMask,
                    userWriteMask, isAbstract, boolAttr(e, "Symmetric", false),
                    localizedText(child(e, UANODESET_NS, "InverseName"), null));
            case "UAObject": {
                UaObjectNode n = new UaObjectNode(context, nodeId, browseName, displayName, description, writeMask,
                    userWriteMask);
                n.setEventNotifier(ubyte(intAttr(e, "EventNotifier", 0)));
                return n;
            }
            case "UAVariable": {
                UaVariableNode n = new UaVariableNode(context, nodeId, browseName, displayName, description,
                    writeMask, userWriteMask);
                n.setDataType(dataType(e));
                n.setValueRank(intAttr(e, "ValueRank", -1));
                n.setArrayDimensions(arrayDimensions(e));
                n.setAccessLevel(ubyte(intAttr(e, "AccessLevel", 1)));
                n.setUserAccessLevel(ubyte(intAttr(e, "UserAccessLevel", intAttr(e, "AccessLevel", 1))));
                n.setMinimumSamplingInterval(Double.valueOf(attr(e, "MinimumSamplingInterval", "0")));
                n.setHistorizing(boolAttr(e, "Historizing", false));
                n.setValue(value(e));
                return n;
            }
            case "UAMethod":
                return new UaMethodNode(context, nodeId, browseName, displayName, description, writeMask,
                    userWriteMask, boolAttr(e, "Executable", true), boolAttr(e, "UserExecutable", true));
            default:
                logger.debug("unsupported element {}", tag);
                return null;
        }
    }

    // ---------------------------------------------------------------------------------------------------- values

    private DataValue value(Element e) {
        Element v = child(e, UANODESET_NS, "Value");
        if (v == null) {
            return new DataValue(Variant.NULL_VALUE);
        }
        Element content = firstChild(v);
        if (content == null) {
            return new DataValue(Variant.NULL_VALUE);
        }
        try {
            Object o = decode(content);
            return new DataValue(o == null ? Variant.NULL_VALUE : new Variant(o));
        } catch (RuntimeException ex) {
            logger.debug("unable to decode value of {}: {}", e.getAttribute("NodeId"), ex.getMessage());
            return new DataValue(Variant.NULL_VALUE);
        }
    }

    private Object decode(Element v) {
        String type = v.getLocalName();
        if (type.startsWith("ListOf")) {
            String itemType = type.substring("ListOf".length());
            List<Object> items = new ArrayList<>();
            for (Element item : children(v, null, null)) {
                items.add(decode(item));
            }
            Class<?> cls = items.isEmpty() ? componentType(itemType) : items.get(0).getClass();
            Object array = java.lang.reflect.Array.newInstance(cls, items.size());
            for (int i = 0; i < items.size(); i++) {
                java.lang.reflect.Array.set(array, i, items.get(i));
            }
            return array;
        }
        String text = v.getTextContent().trim();
        switch (type) {
            case "Boolean":
                return Boolean.valueOf(text);
            case "SByte":
                return Byte.valueOf(text);
            case "Byte":
                return ubyte(Short.parseShort(text));
            case "Int16":
                return Short.valueOf(text);
            case "UInt16":
                return ushort(Integer.parseInt(text));
            case "Int32":
                return Integer.valueOf(text);
            case "UInt32":
                return uint(Long.parseLong(text));
            case "Int64":
                return Long.valueOf(text);
            case "UInt64":
                return ulong(Long.parseUnsignedLong(text));
            case "Float":
                return Float.valueOf(text);
            case "Double":
                return Double.valueOf(text);
            case "String":
                return text;
            case "DateTime":
                return new DateTime(java.time.Instant.parse(text));
            case "ByteString":
                return ByteString.of(Base64.getMimeDecoder().decode(text));
            case "LocalizedText":
                return localizedText(v, "");
            case "QualifiedName":
                return new QualifiedName(nsIndex(Integer.parseInt(childText(v, "NamespaceIndex", "0"))),
                    childText(v, "Name", ""));
            case "NodeId":
                return nodeId(childText(v, "Identifier", text));
            case "ExtensionObject":
                return decodeExtensionObject(v);
            default:
                throw new IllegalArgumentException("unsupported value type " + type);
        }
    }

    private Object decodeExtensionObject(Element v) {
        Element body = child(v, TYPES_NS, "Body");
        Element s = body == null ? null : firstChild(body);
        if (s == null) {
            return null;
        }
        switch (s.getLocalName()) {
            case "Argument": {
                Element dims = child(s, TYPES_NS, "ArrayDimensions");
                UInteger[] arrayDimensions = null;
                if (dims != null && !children(dims, null, null).isEmpty()) {
                    arrayDimensions = children(dims, null, null).stream()
                        .map(d -> uint(Long.parseLong(d.getTextContent().trim()))).toArray(UInteger[]::new);
                }
                Element dt = child(s, TYPES_NS, "DataType");
                return new Argument(childText(s, "Name", ""),
                    nodeId(dt == null ? "i=0" : childText(dt, "Identifier", "i=0")),
                    Integer.valueOf(childText(s, "ValueRank", "-1")), arrayDimensions,
                    localizedText(child(s, TYPES_NS, "Description"), null));
            }
            case "EnumValueType":
                return new EnumValueType(Long.valueOf(childText(s, "Value", "0")),
                    localizedText(child(s, TYPES_NS, "DisplayName"), null),
                    localizedText(child(s, TYPES_NS, "Description"), null));
            case "Range":
                return new Range(Double.valueOf(childText(s, "Low", "0")), Double.valueOf(childText(s, "High", "0")));
            case "EUInformation":
                return new EUInformation(childText(s, "NamespaceUri", null),
                    Integer.valueOf(childText(s, "UnitId", "0")),
                    localizedText(child(s, TYPES_NS, "DisplayName"), null),
                    localizedText(child(s, TYPES_NS, "Description"), null));
            default:
                throw new IllegalArgumentException("unsupported structure " + s.getLocalName());
        }
    }

    private static Class<?> componentType(String type) {
        switch (type) {
            case "Boolean":
                return Boolean.class;
            case "Int32":
                return Integer.class;
            case "UInt32":
                return UInteger.class;
            case "Float":
                return Float.class;
            case "Double":
                return Double.class;
            case "String":
                return String.class;
            case "LocalizedText":
                return LocalizedText.class;
            case "NodeId":
                return NodeId.class;
            default:
                return Object.class;
        }
    }

    // ---------------------------------------------------------------------------------------------------- helpers

    private NodeId dataType(Element e) {
        return nodeId(attr(e, "DataType", "i=24"));
    }

    private UInteger[] arrayDimensions(Element e) {
        String dims = e.getAttribute("ArrayDimensions");
        if (dims == null || dims.isEmpty()) {
            return null;
        }
        String[] parts = dims.split(",");
        UInteger[] result = new UInteger[parts.length];
        for (int i = 0; i < parts.length; i++) {
            result[i] = uint(Long.parseLong(parts[i].trim()));
        }
        return result;
    }

    /** Parse a NodeId or alias of the file and remap its namespace index to the server namespace table. */
    public NodeId nodeId(String s) {
        String resolved = aliases.getOrDefault(s, s);
        NodeId id = NodeId.parse(resolved);
        int ns = id.getNamespaceIndex().intValue();
        if (ns == 0) {
            return id;
        }
        return reindex(id, nsIndex(ns));
    }

    private static NodeId reindex(NodeId id, int ns) {
        Object identifier = id.getIdentifier();
        if (identifier instanceof UInteger) {
            return new NodeId(ns, (UInteger) identifier);
        } else if (identifier instanceof String) {
            return new NodeId(ns, (String) identifier);
        } else if (identifier instanceof java.util.UUID) {
            return new NodeId(ns, (java.util.UUID) identifier);
        } else {
            return new NodeId(ns, (ByteString) identifier);
        }
    }

    private int nsIndex(int fileIndex) {
        Integer i = nsMap.get(fileIndex);
        if (i == null) {
            throw new IllegalArgumentException("namespace index " + fileIndex + " not declared in NamespaceUris");
        }
        return i;
    }

    private QualifiedName qualifiedName(String s) {
        int colon = s.indexOf(':');
        if (colon > 0 && s.substring(0, colon).chars().allMatch(Character::isDigit)) {
            return new QualifiedName(nsIndex(Integer.parseInt(s.substring(0, colon))), s.substring(colon + 1));
        }
        return new QualifiedName(0, s);
    }

    private static LocalizedText localizedText(Element e, String fallback) {
        if (e == null) {
            return fallback == null ? LocalizedText.NULL_VALUE : LocalizedText.english(fallback);
        }
        Element text = child(e, TYPES_NS, "Text");
        if (text != null) {
            Element locale = child(e, TYPES_NS, "Locale");
            return new LocalizedText(locale == null ? null : locale.getTextContent().trim(),
                text.getTextContent().trim());
        }
        String locale = e.getAttribute("Locale");
        return new LocalizedText(locale.isEmpty() ? null : locale, e.getTextContent().trim());
    }

    private static String attr(Element e, String name, String def) {
        String v = e.getAttribute(name);
        return v == null || v.isEmpty() ? def : v;
    }

    private static int intAttr(Element e, String name, int def) {
        return Integer.parseInt(attr(e, name, Integer.toString(def)));
    }

    private static boolean boolAttr(Element e, String name, boolean def) {
        return Boolean.parseBoolean(attr(e, name, Boolean.toString(def)));
    }

    private static String childText(Element e, String name, String def) {
        Element c = child(e, TYPES_NS, name);
        return c == null ? def : c.getTextContent().trim();
    }

    private static Element child(Element parent, String ns, String name) {
        List<Element> l = children(parent, ns, name);
        return l.isEmpty() ? null : l.get(0);
    }

    private static Element firstChild(Element parent) {
        List<Element> l = children(parent, null, null);
        return l.isEmpty() ? null : l.get(0);
    }

    private static List<Element> children(Element parent, String ns, String name) {
        List<Element> result = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() == Node.ELEMENT_NODE && (ns == null || ns.equals(n.getNamespaceURI()))
                && (name == null || name.equals(n.getLocalName()))) {
                result.add((Element) n);
            }
        }
        return result;
    }
}
