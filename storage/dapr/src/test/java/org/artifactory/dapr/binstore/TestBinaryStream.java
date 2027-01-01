package org.artifactory.dapr.binstore;

import org.jfrog.storage.binstore.ifc.BinaryStream;
import org.jfrog.storage.binstore.ifc.model.BinaryElement;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;

/**
 * A {@link BinaryStream} as the binary store hands one to a provider: the checksums are known only once the stream
 * has been read to the end and closed.
 */
class TestBinaryStream implements BinaryStream {

    private final MessageDigest sha1;
    private final MessageDigest sha2;
    private final MessageDigest md5;
    private final InputStream in;
    private boolean closed;
    private long length;
    private String sha1Hex;
    private String sha2Hex;
    private String md5Hex;

    TestBinaryStream(byte[] content) {
        this(new ByteArrayInputStream(content));
    }

    TestBinaryStream(InputStream source) {
        try {
            sha1 = MessageDigest.getInstance("SHA-1");
            sha2 = MessageDigest.getInstance("SHA-256");
            md5 = MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        in = new DigestInputStream(new DigestInputStream(new DigestInputStream(source, sha1), sha2), md5) {
            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                int n = super.read(b, off, len);
                if (n > 0) {
                    length += n;
                } else if (n < 0) {
                    // like Artifactory's binary streams: the checksums are known once the content is exhausted
                    finish();
                }
                return n;
            }
        };
    }

    static String sha1Of(byte[] content) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(content));
    }

    @Override
    public String getSha1() {
        return sha1Hex;
    }

    @Override
    public String getSha2() {
        return sha2Hex;
    }

    @Override
    public String getMd5() {
        return md5Hex;
    }

    @Override
    public BinaryElement getBinaryElement() {
        return null;
    }

    @Override
    public Map<String, String> getHeaders() {
        return Map.of();
    }

    @Override
    public InputStream getStream() {
        return in;
    }

    @Override
    public long getLength() {
        return length;
    }

    @Override
    public void close() throws IOException {
        if (!closed) {
            closed = true;
            in.close();
            finish();
        }
    }

    private void finish() {
        if (sha1Hex == null) {
            sha1Hex = HexFormat.of().formatHex(sha1.digest());
            sha2Hex = HexFormat.of().formatHex(sha2.digest());
            md5Hex = HexFormat.of().formatHex(md5.digest());
        }
    }
}
