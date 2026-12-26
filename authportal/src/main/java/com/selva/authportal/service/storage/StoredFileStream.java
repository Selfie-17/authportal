package com.selva.authportal.service.storage;

import com.selva.authportal.exception.StorageUnavailableException;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/** Reports a read that breaks off as a storage fault, so it is not mistaken for a reader who left. */
final class StoredFileStream extends FilterInputStream {

    StoredFileStream(InputStream in) {
        super(in);
    }

    @Override
    public int read() throws IOException {
        try {
            return super.read();
        } catch (IOException e) {
            throw broken(e);
        }
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        try {
            return super.read(buffer, offset, length);
        } catch (IOException e) {
            throw broken(e);
        }
    }

    private static StorageUnavailableException broken(IOException e) {
        return new StorageUnavailableException("Reading a stored file was interrupted.", e);
    }
}
