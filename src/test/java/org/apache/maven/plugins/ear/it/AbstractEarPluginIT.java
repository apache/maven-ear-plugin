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
package org.apache.maven.plugins.ear.it;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FilenameFilter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.jar.JarFile;
import java.util.jar.JarInputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;

import org.apache.maven.executor.ExecutorException;
import org.apache.maven.executor.ExecutorHelper;
import org.apache.maven.executor.ExecutorRequest;
import org.apache.maven.executor.ExecutorResult;
import org.apache.maven.plugins.ear.util.ResourceEntityResolver;
import org.codehaus.plexus.util.FileUtils;
import org.junit.jupiter.api.Assertions;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;
import org.xmlunit.builder.DiffBuilder;
import org.xmlunit.diff.Diff;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Base class for ear test cases.
 *
 * @author <a href="snicoll@apache.org">Stephane Nicoll</a>
 */
public abstract class AbstractEarPluginIT {

    private static final String FINAL_NAME_PREFIX = "maven-ear-plugin-test-";

    private static final String FINAL_NAME_SUFFIX = "-99.0";

    /**
     * The base directory.
     */
    private File basedir;

    private File settingsFile = new File(getBasedir().getAbsolutePath(), "target/test-classes/settings.xml");

    /**
     * Execute the EAR plugin for the specified project.
     *
     * @param projectName the name of the project
     * @param expectNoError true/false
     * @param cleanBeforeExecute call clean plugin before execution
     * @return the base directory of the project
     */
    protected File executeMojo(final String projectName, boolean expectNoError, boolean cleanBeforeExecute)
            throws IOException {
        return executeMojo(getTestDir(projectName), expectNoError, cleanBeforeExecute);
    }

    protected File executeMojo(File testDir, boolean expectNoError, boolean cleanBeforeExecute) throws IOException {
        String projectName = testDir.getName();
        System.out.println("  Building: " + projectName);

        String mavenHome = System.getProperty("maven.home");
        if (mavenHome == null || mavenHome.isEmpty()) {
            fail("The 'maven.home' system property must be set to the Maven installation used to run "
                    + "the integration tests (see the maven-failsafe-plugin configuration in pom.xml)");
        }

        List<String> arguments = new ArrayList<>();
        if (cleanBeforeExecute) {
            arguments.add("clean");
        }
        arguments.add("package");
        // Let's add alternate settings.xml setting so that the latest dependencies are used
        arguments.add("-s");
        arguments.add(settingsFile.getAbsolutePath());
        arguments.add("-X");
        String localRepo = System.getProperty("localRepositoryPath");
        arguments.add("-Dmaven.repo.local=" + localRepo);

        ExecutorResult result;
        // forked on purpose: embedding Maven 4 inside the test JVM hangs (apache/maven-executor#47)
        try (ExecutorHelper executorHelper =
                ExecutorHelper.forMavenInstallation(Paths.get(mavenHome), ExecutorHelper.Mode.FORKED)) {
            ExecutorRequest request = ExecutorRequest.mavenBuilder()
                    .cwd(testDir.toPath())
                    .arguments(arguments)
                    .grabOutputAsString(true)
                    .build();
            result = executorHelper.execute(request);
        } catch (ExecutorException e) {
            throw new IOException("Failed to execute Maven for project " + projectName, e);
        }

        writeBuildLog(testDir, result);

        // If no error is expected make sure that the build was successful and error logs are free
        if (expectNoError) {
            verifyErrorFreeLog(result, projectName);
        }
        return testDir;
    }

    /**
     * Execute the EAR plugin for the specified project.
     *
     * @param projectName the name of the project
     * @return the base directory of the project
     */
    protected File executeMojo(final String projectName) throws IOException {
        return executeMojo(projectName, true, true);
    }

    /**
     * Writes the captured build output to a {@code log.txt} file in the test project's base directory, mirroring
     * the log file the previous test harness used to leave behind for debugging.
     *
     * @param testDir the base directory of the tested project
     * @param result the result of the Maven execution
     */
    private static void writeBuildLog(final File testDir, final ExecutorResult result) throws IOException {
        File logFile = new File(testDir, "log.txt");
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(logFile), StandardCharsets.UTF_8)) {
            writer.write(result.stdOutString().orElse(""));
            writer.write(result.stdErrString().orElse(""));
        }
    }

    /**
     * Asserts that the given execution was successful and that its captured output does not contain an
     * {@code [ERROR]} line.
     *
     * @param result the result of the Maven execution
     * @param projectName the name of the tested project
     */
    private static void verifyErrorFreeLog(final ExecutorResult result, final String projectName) {
        assertTrue(
                result.success(),
                "Build of project " + projectName + " was not successful, exit code: "
                        + result.exitCode().map(String::valueOf).orElse("unknown"));
        String stdOut = result.stdOutString().orElse("");
        String stdErr = result.stdErrString().orElse("");
        assertFalse(stdOut.contains("[ERROR]"), "Found [ERROR] in build stdout of project " + projectName);
        assertFalse(stdErr.contains("[ERROR]"), "Found [ERROR] in build stderr of project " + projectName);
    }

    /**
     * Executes the specified projects and asserts the given artifacts. Asserts the deployment descriptors are valid.
     * Asserts Class-Path entry of manifest of EAR modules.
     *
     * @param projectName the project to test
     * @param earModuleName the name of 1st level EAR module in multi-module project or {@code null}
     *                      if project is single-module
     * @param expectedArtifacts the list of artifacts to be found in the EAR archive
     * @param artifactsDirectory whether the artifact from {@code expectedArtifacts} list is an exploded or not
     * @param artifactsToValidateManifest the list of EAR archive artifacts to validate Class-Path entry of artifact
     *                                    manifest or {@code null} if there is no need to validate Class-Path entry
     * @param artifactsToValidateManifestDirectory whether the artifact from {@code artifactsToValidateManifest} list is
     *                                             an exploded or not, can be {@code null} if
     *                                             {@code artifactsToValidateManifest} is {@code null}
     * @param expectedClassPathElements the list of elements of Class-Path entry of manifest, rows should match
     *                                  artifacts passed in {@code artifactsToValidateManifest} parameter;
     *                                  can be {@code null} if {@code artifactsToValidateManifest} is {@code null}
     * @param cleanBeforeExecute call clean plugin before execution
     * @return the base directory of the project
     */
    protected File doTestProject(
            final String projectName,
            final String earModuleName,
            final String[] expectedArtifacts,
            boolean[] artifactsDirectory,
            final String[] artifactsToValidateManifest,
            boolean[] artifactsToValidateManifestDirectory,
            final String[][] expectedClassPathElements,
            final boolean cleanBeforeExecute)
            throws IOException {
        final File baseDir = executeMojo(projectName, true, cleanBeforeExecute);

        final File earModuleDir = getEarModuleDirectory(baseDir, earModuleName);
        assertEarArchive(earModuleDir, projectName);
        assertEarDirectory(earModuleDir, projectName);
        assertArchiveContent(earModuleDir, projectName, expectedArtifacts, artifactsDirectory);
        assertDeploymentDescriptors(earModuleDir, projectName);
        assertClassPathElements(
                earModuleDir,
                projectName,
                artifactsToValidateManifest,
                artifactsToValidateManifestDirectory,
                expectedClassPathElements);

        return baseDir;
    }

    /**
     * Executes the specified projects and asserts the given artifacts. Assert the deployment descriptors are valid.
     *
     * @param projectName the project to test
     * @param expectedArtifacts the list of artifacts to be found in the EAR archive
     * @param artifactsDirectory whether the artifact from {@code expectedArtifacts} list is an exploded or not
     * @return the base directory of the project
     */
    protected File doTestProject(
            final String projectName, final String[] expectedArtifacts, final boolean[] artifactsDirectory)
            throws IOException {
        return doTestProject(projectName, null, expectedArtifacts, artifactsDirectory, null, null, null, true);
    }

    /**
     * Executes the specified projects and asserts the given artifacts as artifacts (non directory)
     *
     * @param projectName the project to test
     * @param expectedArtifacts the list of artifacts to be found in the EAR archive
     * @return the base directory of the project
     */
    protected File doTestProject(final String projectName, final String[] expectedArtifacts) throws IOException {
        return doTestProject(projectName, expectedArtifacts, new boolean[expectedArtifacts.length]);
    }

    /**
     * Executes the specified projects and asserts the given artifacts as artifacts (non directory)
     *
     * @param projectName the project to test
     * @param expectedArtifacts the list of artifacts to be found in the EAR archive
     * @param cleanBeforeExecute call clean plugin before execution
     * @return the base directory of the project
     */
    protected File doTestProject(final String projectName, final String[] expectedArtifacts, boolean cleanBeforeExecute)
            throws IOException {
        return doTestProject(
                projectName,
                null,
                expectedArtifacts,
                new boolean[expectedArtifacts.length],
                null,
                null,
                null,
                cleanBeforeExecute);
    }

    protected void assertEarArchive(final File baseDir, final String projectName) {
        assertTrue(getEarArchive(baseDir, projectName).exists(), "EAR archive does not exist");
    }

    protected void assertEarDirectory(final File baseDir, final String projectName) {
        assertTrue(getEarDirectory(baseDir, projectName).exists(), "EAR archive directory does not exist");
    }

    protected File getEarModuleDirectory(final File baseDir, final String earModuleName) {
        return earModuleName == null ? baseDir : new File(baseDir, earModuleName);
    }

    protected File getTargetDirectory(final File basedir) {
        return new File(basedir, "target");
    }

    protected File getEarArchive(final File baseDir, final String projectName) {
        return new File(getTargetDirectory(baseDir), buildFinalName(projectName) + ".ear");
    }

    protected File getEarDirectory(final File baseDir, final String projectName) {
        return new File(getTargetDirectory(baseDir), buildFinalName(projectName));
    }

    protected String buildFinalName(final String projectName) {
        return FINAL_NAME_PREFIX + projectName + FINAL_NAME_SUFFIX;
    }

    private void assertArchiveContent(
            final File baseDir,
            final String projectName,
            final String[] artifactNames,
            final boolean[] artifactsDirectory) {
        // sanity check
        assertEquals(
                artifactNames.length, artifactsDirectory.length, "Wrong parameter, artifacts mismatch directory flags");

        File dir = getEarDirectory(baseDir, projectName);

        // Let's build the expected directories sort list
        final List<File> expectedDirectories = new ArrayList<>();
        for (int i = 0; i < artifactsDirectory.length; i++) {
            if (artifactsDirectory[i]) {
                expectedDirectories.add(new File(dir, artifactNames[i]));
            }
        }

        final List<File> actualFiles = buildArchiveContentFiles(dir, expectedDirectories);
        assertEquals(artifactNames.length, actualFiles.size(), "Artifacts mismatch " + actualFiles);
        for (int i = 0; i < artifactNames.length; i++) {
            String artifactName = artifactNames[i];
            final boolean isDirectory = artifactsDirectory[i];
            File expectedFile = new File(dir, artifactName);

            assertEquals(
                    isDirectory,
                    expectedFile.isDirectory(),
                    "Artifact[" + artifactName + "] not in the right form (exploded/archive");
            assertTrue(actualFiles.contains(expectedFile), "Artifact[" + artifactName + "] not found in ear archive");
        }
    }

    /**
     * Asserts that given EAR archive artifacts have expected entries and don't have unexpected entries.
     *
     * @param baseDir the directory of the tested project
     * @param projectName the project to test
     * @param earModuleName the name of 1st level EAR module in multi-module project or {@code null}
     *                      if project is single-module
     * @param artifacts the list of artifacts to be found in the EAR archive
     * @param artifactsDirectory whether the artifact from {@code artifacts} list is an exploded or not
     * @param includedEntries entries which should exist in artifacts, rows should match artifacts passed in
     *                        {@code artifacts} parameter; can be {@code null} if there is no need to assert
     *                        existence of entries in artifacts
     * @param excludedEntries entries which should not exist in artifacts, rows should match artifacts passed in
     *                        {@code artifacts} parameter; can be {@code null} if there is no need to assert
     *                        absence of paths in artifacts
     * @throws IOException exception in case of failure during reading of artifact archive.
     */
    protected void assertEarModulesContent(
            final File baseDir,
            final String projectName,
            final String earModuleName,
            final String[] artifacts,
            final boolean[] artifactsDirectory,
            final String[][] includedEntries,
            final String[][] excludedEntries)
            throws IOException {
        assertTrue(
                artifacts.length <= artifactsDirectory.length, "Wrong parameter, artifacts mismatch directory flags");
        if (includedEntries != null) {
            assertTrue(
                    artifacts.length <= includedEntries.length,
                    "Rows of includedEntries parameter should match items of artifacts parameter");
        }
        if (excludedEntries != null) {
            assertTrue(
                    artifacts.length <= excludedEntries.length,
                    "Rows of excludedEntries parameter should match items of artifacts parameter");
        }

        final File earDirectory = getEarDirectory(getEarModuleDirectory(baseDir, earModuleName), projectName);
        for (int i = 0; i < artifacts.length; ++i) {
            final String artifactName = artifacts[i];
            final File module = new File(earDirectory, artifactName);
            assertTrue(module.exists(), "Artifact [" + artifactName + "] should exist in EAR");

            final boolean artifactDirectory = artifactsDirectory[i];
            assertEquals(
                    artifactDirectory,
                    module.isDirectory(),
                    "Artifact [" + artifactName + "] should be a " + (artifactDirectory ? "directory" : "file"));

            if (includedEntries == null && excludedEntries == null) {
                continue;
            }

            final boolean includedEntriesDefined =
                    includedEntries != null && includedEntries[i] != null && includedEntries[i].length != 0;
            final boolean excludedEntriesDefined =
                    excludedEntries != null && excludedEntries[i] != null && excludedEntries[i].length != 0;
            if (!includedEntriesDefined && !excludedEntriesDefined) {
                continue;
            }

            if (artifactDirectory) {
                if (includedEntriesDefined) {
                    for (String includedEntry : includedEntries[i]) {
                        if (includedEntry == null || includedEntry.length() == 0) {
                            continue;
                        }
                        final File inclusion = new File(artifactName, includedEntry);
                        assertTrue(
                                inclusion.exists(),
                                "Entry [" + includedEntry + "] should exist in artifact [" + artifactName + "] of EAR");
                    }
                }
                if (excludedEntriesDefined) {
                    for (String excludedEntry : excludedEntries[i]) {
                        if (excludedEntry == null || excludedEntry.length() == 0) {
                            continue;
                        }
                        final File exclusion = new File(artifactName, excludedEntry);
                        assertFalse(
                                exclusion.exists(),
                                "Entry [" + excludedEntry + "] should not exist in artifact [" + artifactName
                                        + "] of EAR");
                    }
                }
            } else {
                try (JarFile moduleJar = new JarFile(module)) {
                    if (includedEntriesDefined) {
                        for (String includedEntry : includedEntries[i]) {
                            if (includedEntry == null || includedEntry.length() == 0) {
                                continue;
                            }
                            final ZipEntry inclusion = moduleJar.getEntry(includedEntry);
                            assertNotNull(
                                    inclusion,
                                    "Entry [" + includedEntry + "] should exist in artifact [" + artifactName
                                            + "] of EAR");
                        }
                    }
                    if (excludedEntriesDefined) {
                        for (String excludedEntry : excludedEntries[i]) {
                            if (excludedEntry == null || excludedEntry.length() == 0) {
                                continue;
                            }
                            final ZipEntry exclusion = moduleJar.getEntry(excludedEntry);
                            assertNull(
                                    exclusion,
                                    "Entry [" + excludedEntry + "] should not exist in artifact [" + artifactName
                                            + "] of EAR");
                        }
                    }
                }
            }
        }
    }

    private static List<File> buildArchiveContentFiles(final File baseDir, final List<File> expectedDirectories) {
        final List<File> result = new ArrayList<>();
        addFiles(baseDir, result, expectedDirectories);

        return result;
    }

    private static void addFiles(final File directory, final List<File> files, final List<File> expectedDirectories) {
        File[] result = directory.listFiles(new FilenameFilter() {
            @Override
            public boolean accept(File dir, String name) {
                return !name.equals("META-INF");
            }
        });

        /*
         * Kinda complex. If we found a file, we always add it to the list of files. If a directory is within the
         * expectedDirectories short list we add it but we don't add it's content. Otherwise, we don't add the directory
         * *BUT* we browse it's content
         */
        for (File file : result) {
            if (file.isFile()) {
                files.add(file);
            } else if (expectedDirectories.contains(file)) {
                files.add(file);
            } else {
                addFiles(file, files, expectedDirectories);
            }
        }
    }

    private File getBasedir() {
        if (basedir != null) {
            return basedir;
        }

        final String basedirString = System.getProperty("basedir");
        if (basedirString == null) {
            basedir = new File("");
        } else {
            basedir = new File(basedirString);
        }
        return basedir;
    }

    protected File getTestDir(String projectName) throws IOException {
        return extractTestProjectResources(getClass(), "/projects/" + projectName);
    }

    /**
     * Extracts the test project resources found at the given classpath resource path into a fresh directory under
     * {@code java.io.tmpdir} (or {@code maven.test.tmpdir} if set), mirroring the extraction previously performed
     * by the previous test harness's resource extraction utility.
     *
     * @param cls the class whose classloader is used to locate the resource
     * @param resourcePath the classpath resource path of the test project, e.g. {@code /projects/project-001}
     * @return the directory the resources were extracted to
     */
    private static File extractTestProjectResources(final Class<?> cls, final String resourcePath) throws IOException {
        String tmpDirPath = System.getProperty("maven.test.tmpdir", System.getProperty("java.io.tmpdir"));
        File destDir = new File(new File(tmpDirPath), resourcePath);
        FileUtils.deleteDirectory(destDir);

        URL resource = cls.getResource(resourcePath);
        if (resource == null) {
            throw new IllegalArgumentException("Resource not found: " + resourcePath);
        }
        try {
            File sourceDir = new File(resource.toURI());
            FileUtils.copyDirectoryStructure(sourceDir, destDir);
        } catch (URISyntaxException e) {
            throw new IOException("Couldn't convert URL to File: " + resource, e);
        }
        return destDir;
    }

    // Generated application.xml stuff

    /**
     * Asserts that the deployment descriptors have been generated successfully.
     *
     * This test assumes that deployment descriptors are located in the {@code expected-META-INF} directory of the
     * project. Note that the {@code MANIFEST.mf} file is ignored and is not tested.
     *
     * @param baseDir the directory of the tested project
     * @param projectName the name of the project
     * @throws IOException exception in case of an error.
     */
    protected void assertDeploymentDescriptors(final File baseDir, final String projectName) throws IOException {
        final File earDirectory = getEarDirectory(baseDir, projectName);
        final File[] actualDeploymentDescriptors = getDeploymentDescriptors(new File(earDirectory, "META-INF"));
        final File[] expectedDeploymentDescriptors = getDeploymentDescriptors(new File(baseDir, "expected-META-INF"));

        if (expectedDeploymentDescriptors == null) {
            assertNull(actualDeploymentDescriptors, "No deployment descriptor was expected");
        } else {
            assertNotNull(actualDeploymentDescriptors, "Missing deployment descriptor");

            // Make sure we have the same number of files
            assertEquals(
                    expectedDeploymentDescriptors.length,
                    actualDeploymentDescriptors.length,
                    "Number of Deployment descriptor(s) mismatch");

            // Sort the files so that we have the same behavior here
            Arrays.sort(expectedDeploymentDescriptors);
            Arrays.sort(actualDeploymentDescriptors);

            for (int i = 0; i < expectedDeploymentDescriptors.length; i++) {
                File expectedDeploymentDescriptor = expectedDeploymentDescriptors[i];
                File actualDeploymentDescriptor = actualDeploymentDescriptors[i];

                assertEquals(
                        expectedDeploymentDescriptor.getName(),
                        actualDeploymentDescriptor.getName(),
                        "File name mismatch");

                try {
                    DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
                    dbf.setNamespaceAware(true);
                    dbf.setValidating(true);
                    DocumentBuilder docBuilder = dbf.newDocumentBuilder();
                    docBuilder.setEntityResolver(new ResourceEntityResolver());
                    docBuilder.setErrorHandler(new DefaultHandler());

                    final Diff myDiff = DiffBuilder.compare(docBuilder.parse(expectedDeploymentDescriptor))
                            .withTest(docBuilder.parse(actualDeploymentDescriptor))
                            .ignoreComments()
                            .build();
                    assertFalse(myDiff.hasDifferences(), myDiff.toString());
                } catch (SAXException | ParserConfigurationException e) {
                    e.printStackTrace();
                    fail("Could not assert deployment descriptor " + e.getMessage());
                }
            }
        }
    }

    private static File[] getDeploymentDescriptors(final File ddDirectory) {
        return ddDirectory.listFiles(new FilenameFilter() {
            @Override
            public boolean accept(File dir, String name) {
                return !name.equalsIgnoreCase("manifest.mf");
            }
        });
    }

    /**
     * Asserts that given EAR archive artifacts have expected elements in artifact manifest Class-Path entry.
     *
     * @param baseDir the directory of the tested project
     * @param projectName the name of the project
     * @param artifacts the list of EAR archive artifacts to validate Class-Path entry of artifact manifest or
     *                  {@code null} if there is no need to validate Class-Path entry
     * @param artifactsDirectory whether the artifact from {@code artifacts} list is an exploded or not,
     *                           can be {@code null} if {@code artifacts} is {@code null}
     * @param expectedClassPathElements the list of expected elements of Class-Path entry of manifest, rows should match
     *                                  artifacts passed in {@code artifacts} parameter; can be {@code null}
     *                                  if {@code artifacts} is {@code null}
     * @throws IOException exception in case of failure during reading of artifact manifest.
     */
    protected void assertClassPathElements(
            final File baseDir,
            String projectName,
            String[] artifacts,
            boolean[] artifactsDirectory,
            String[][] expectedClassPathElements)
            throws IOException {
        if (artifacts == null) {
            return;
        }

        assertNotNull(artifactsDirectory, "artifactsDirectory should be provided if artifacts is provided");
        assertTrue(
                artifacts.length <= artifactsDirectory.length,
                "Size of artifactsDirectory should match size of artifacts parameter");
        assertNotNull(
                expectedClassPathElements, "expectedClassPathElements should be provided if artifacts is provided");
        assertTrue(
                artifacts.length <= expectedClassPathElements.length,
                "Rows of expectedClassPathElements parameter should match items of artifacts parameter");

        final File earFile = getEarArchive(baseDir, projectName);
        for (int i = 0; i < artifacts.length; ++i) {
            final String moduleArtifact = artifacts[i];
            final String[] classPathElements = getClassPathElements(earFile, moduleArtifact, artifactsDirectory[i]);
            if (expectedClassPathElements[i] == null) {
                assertNull(
                        classPathElements,
                        "Class-Path entry should not exist in module [" + moduleArtifact + "] manifest");
            } else {
                Assertions.assertArrayEquals(
                        expectedClassPathElements[i],
                        classPathElements,
                        "Wrong elements of Class-Path entry of module [" + moduleArtifact + "] manifest");
            }
        }
    }

    /**
     * Retrieves elements of Class-Path entry of manifest of given EAR module.
     *
     * @param earFile the EAR file to investigate
     * @param artifact the name of artifact in EAR archive representing EAR module
     * @return elements of Class-Path entry of manifest of EAR module which is represented by
     * {@code artifact} artifact in {@code earFile} file
     */
    protected String[] getClassPathElements(final File earFile, final String artifact, final boolean directory)
            throws IOException {
        final String classPath;
        try (JarFile earJarFile = new JarFile(earFile)) {
            final ZipEntry moduleEntry = earJarFile.getEntry(artifact);
            assertNotNull(moduleEntry, "Artifact [" + artifact + "] should exist in EAR");
            if (directory) {
                final String manifestEntryName = artifact + "/META-INF/MANIFEST.MF";
                final ZipEntry manifestEntry = earJarFile.getEntry(manifestEntryName);
                assertNotNull(manifestEntry, manifestEntryName + " manifest file should exist in EAR");
                try (InputStream manifestInputStream = earJarFile.getInputStream(manifestEntry)) {
                    final Manifest manifest = new Manifest(manifestInputStream);
                    classPath = manifest.getMainAttributes().getValue("Class-Path");
                }
            } else {
                try (InputStream moduleInputStream = earJarFile.getInputStream(moduleEntry);
                        JarInputStream moduleJarInputStream = new JarInputStream(moduleInputStream)) {
                    final Manifest manifest = moduleJarInputStream.getManifest();
                    assertNotNull(manifest, "Artifact [" + artifact + "] of EAR should have manifest");
                    classPath = manifest.getMainAttributes().getValue("Class-Path");
                }
            }
        }
        if (classPath == null) {
            return null;
        }
        final String trimmedClassPath = classPath.trim();
        if (trimmedClassPath.length() == 0) {
            return new String[0];
        }
        return trimmedClassPath.split(" ");
    }
}
