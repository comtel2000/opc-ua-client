package org.comtel2000.opcua.packml;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import org.eclipse.milo.opcua.stack.core.types.builtin.ByteString;
import org.eclipse.milo.opcua.stack.core.types.builtin.ExtensionObject;
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId;

/**
 * Hand written OPC UA binary encoding of the PackML structures used by the sample (see the binary TypeDictionary of
 * the PackML nodeset). A real product would generate codecs from the nodeset instead.
 */
public final class PackMLStructs {

    private PackMLStructs() {
    }

    /** PackMLCountDataType: ID Int32, Name String, Unit EUInformation, Count Int32, AccCount Int32 */
    public static ExtensionObject countDataType(NodeId binaryEncodingId, int id, String name, String unitName,
                                                int count, int accCount) {
        Writer w = new Writer();
        w.int32(id);
        w.string(name);
        // EUInformation: NamespaceUri String, UnitId Int32, DisplayName LocalizedText, Description LocalizedText
        w.string("http://www.opcfoundation.org/UA/units/un/cefact");
        w.int32(4404786); // UNECE common code "C62" ("one", used for piece counts) as defined in OPC 10000-8
        w.localizedText(unitName);
        w.localizedText(null);
        w.int32(count);
        w.int32(accCount);
        return new ExtensionObject(ByteString.of(w.toByteArray()), binaryEncodingId);
    }

    /**
     * Reads Number, ControlCmdNumber and CmdValue of a binary encoded PackMLRemoteInterfaceDataType (the trailing
     * Parameter array is ignored).
     *
     * @return {Number, ControlCmdNumber, CmdValue}
     */
    public static int[] remoteInterface(ExtensionObject xo) {
        Object body = xo.getBody();
        if (!(body instanceof ByteString) || ((ByteString) body).bytes() == null) {
            throw new IllegalArgumentException("binary encoded PackMLRemoteInterfaceDataType expected");
        }
        ByteBuffer b = ByteBuffer.wrap(((ByteString) body).bytes()).order(ByteOrder.LITTLE_ENDIAN);
        return new int[]{b.getInt(), b.getInt(), b.getInt()};
    }

    private static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        void int32(int v) {
            out.write(v & 0xff);
            out.write((v >> 8) & 0xff);
            out.write((v >> 16) & 0xff);
            out.write((v >> 24) & 0xff);
        }

        void string(String s) {
            if (s == null) {
                int32(-1);
                return;
            }
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            int32(b.length);
            out.write(b, 0, b.length);
        }

        void localizedText(String text) {
            if (text == null) {
                out.write(0);
                return;
            }
            out.write(0x02); // text only
            string(text);
        }

        byte[] toByteArray() {
            return out.toByteArray();
        }
    }
}
