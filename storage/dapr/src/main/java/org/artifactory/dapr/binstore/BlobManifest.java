package org.artifactory.dapr.binstore;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * The state store record of one stored binary: its checksums and length, and where its content lives in the
 * binding (objects {@code <prefix><upload>.<i>} for i in 0..chunks-1).
 *
 * @param v         record format version (1)
 * @param sha1      SHA-1 of the content (also the state key's suffix)
 * @param sha2      SHA-256 of the content
 * @param md5       MD5 of the content
 * @param length    content length in bytes
 * @param chunkSize bytes per chunk (the last chunk may be shorter)
 * @param chunks    number of chunk objects
 * @param upload    the upload id naming the chunk objects
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BlobManifest(int v, String sha1, String sha2, String md5, long length, int chunkSize, int chunks,
                           String upload) {

    static final int VERSION = 1;
}
