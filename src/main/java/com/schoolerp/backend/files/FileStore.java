package com.schoolerp.backend.files;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;

/** Where the content of uploaded files is kept. place: such as "school-1/2026-12/<id>.pdf". */
interface FileStore {
    void put(String place, Path content, String type) throws IOException;
    InputStream get(String place) throws IOException;
    void delete(String place) throws IOException;
}
