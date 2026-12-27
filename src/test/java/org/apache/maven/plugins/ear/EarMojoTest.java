/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.maven.plugins.ear;

import java.io.File;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EarMojoTest {

    @TempDir
    File tempDir;

    @Test
    void testGetEarFileWithNullClassifier() throws Exception {
        File result = EarMojo.getEarFile(tempDir.getAbsolutePath(), "myapp", null);
        assertEquals(new File(tempDir, "myapp.ear"), result);
    }

    @Test
    void testGetEarFileWithClassifier() throws Exception {
        File result = EarMojo.getEarFile(tempDir.getAbsolutePath(), "myapp", "sources");
        assertEquals(new File(tempDir, "myapp-sources.ear"), result);
    }

    @Test
    void testGetEarFileWithDashPrefixedClassifier() throws Exception {
        File result = EarMojo.getEarFile(tempDir.getAbsolutePath(), "myapp", "-sources");
        assertEquals(new File(tempDir, "myapp-sources.ear"), result);
    }

    @Test
    void testRelativePathFromDifferentFileSystemProvider() throws Exception {
        Path archive = tempDir.toPath().resolve("module.war");
        try (ZipOutputStream ignored = new ZipOutputStream(Files.newOutputStream(archive))) {
            // Create an empty archive before mounting it as a file system.
        }

        try (FileSystem archiveFileSystem = FileSystems.newFileSystem(archive, (ClassLoader) null)) {
            Path destination = archiveFileSystem.getPath("/META-INF/application.xml");
            Path relative = EarMojo.relativePathFromWorkDirectory(tempDir.toPath(), destination);
            assertEquals(tempDir.toPath().getFileSystem().getPath("META-INF", "application.xml"), relative);
        }
    }

    @Test
    void testParseUnpackTypesIgnoresEmptyAndWhitespaceEntries() {
        assertEquals(Arrays.asList("jar", "war"), EarMojo.parseUnpackTypes("jar,war,"));
        assertEquals(Arrays.asList("jar", "war"), EarMojo.parseUnpackTypes("jar,,war"));
        assertEquals(Arrays.asList("jar", "war"), EarMojo.parseUnpackTypes("jar, war,"));
        assertEquals(Arrays.asList("jar", "war"), EarMojo.parseUnpackTypes("jar, ,war"));
        assertEquals(Arrays.asList(), EarMojo.parseUnpackTypes(null));
    }

    @Test
    void rootLibraryDirectoryResolvesInsideUnpackedModule() {
        Path moduleRoot = tempDir.toPath();

        assertEquals(moduleRoot, EarMojo.resolveModuleLibDirectory(moduleRoot, "/"));
    }
}
