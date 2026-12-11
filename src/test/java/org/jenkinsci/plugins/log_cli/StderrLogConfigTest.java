package org.jenkinsci.plugins.log_cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.ExtensionList;
import hudson.util.RingBufferLogHandler;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.ConsoleHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class StderrLogConfigTest {

    private static final AtomicReference<ByteArrayOutputStream> CAPTURED_ERR = new AtomicReference<>();
    private static PrintStream originalErr;
    private static List<Handler> originalRootHandlers;
    private static ConsoleHandler testRootConsoleHandler;

    @BeforeAll
    static void installErrCapture() {
        originalErr = System.err;
        PrintStream tee = new PrintStream(
                new OutputStream() {
                    @Override
                    public void write(int b) throws IOException {
                        ByteArrayOutputStream out = CAPTURED_ERR.get();
                        if (out != null) {
                            out.write(b);
                        }
                        originalErr.write(b);
                    }

                    @Override
                    public void write(byte[] b, int off, int len) throws IOException {
                        ByteArrayOutputStream out = CAPTURED_ERR.get();
                        if (out != null) {
                            out.write(b, off, len);
                        }
                        originalErr.write(b, off, len);
                    }

                    @Override
                    public void flush() {
                        originalErr.flush();
                    }
                },
                true,
                StandardCharsets.UTF_8);
        System.setErr(tee);

        Logger root = Logger.getLogger("");
        originalRootHandlers = new ArrayList<>();
        for (Handler h : root.getHandlers()) {
            if (h instanceof ConsoleHandler) {
                originalRootHandlers.add(h);
                root.removeHandler(h);
            }
        }
        testRootConsoleHandler = new ConsoleHandler();
        testRootConsoleHandler.setLevel(Level.INFO);
        root.addHandler(testRootConsoleHandler);
    }

    @AfterAll
    static void restoreErr() {
        Logger root = Logger.getLogger("");
        if (testRootConsoleHandler != null) {
            root.removeHandler(testRootConsoleHandler);
            testRootConsoleHandler.close();
        }
        if (originalRootHandlers != null) {
            for (Handler h : originalRootHandlers) {
                root.addHandler(h);
            }
        }
        if (originalErr != null) {
            System.setErr(originalErr);
        }
    }

    @Test
    void stderrLoggingAvoidsDuplicatesAcrossThresholdsAndHierarchies(JenkinsRule r) {
        StderrLogConfig config = ExtensionList.lookupSingleton(StderrLogConfig.class);
        try {
            verifySingleEmissionWithInfoRoot(config);
            verifyEmissionWhenRootThresholdIsHigher(config);
            verifyNestedTargetsAndParentHandlers(config);
            verifyEmissionWhenParentPropagationIsDisabled(config);
        } finally {
            testRootConsoleHandler.setLevel(Level.INFO);
            config.setTargets(null);
            CAPTURED_ERR.set(null);
        }
    }

    private void verifySingleEmissionWithInfoRoot(StderrLogConfig config) {
        ByteArrayOutputStream captured = startCapture(Level.INFO);
        String loggerName = "org.jenkinsci.plugins.log_cli.test.single";
        Logger logger = Logger.getLogger(loggerName);
        config.setTargets(List.of(new StderrLogConfig.Target(loggerName, "FINE")));

        logger.fine("fine-msg-175");
        logger.info("info-msg-175");
        logger.warning("warn-msg-175");

        String stderr = captured.toString(StandardCharsets.UTF_8);
        assertEquals(1, countOccurrences(stderr, "fine-msg-175"), stderr);
        assertEquals(1, countOccurrences(stderr, "info-msg-175"), stderr);
        assertEquals(1, countOccurrences(stderr, "warn-msg-175"), stderr);
        assertTrue(logger.getUseParentHandlers(), "parent handlers should remain enabled for system log");
    }

    private void verifyEmissionWhenRootThresholdIsHigher(StderrLogConfig config) {
        ByteArrayOutputStream captured = startCapture(Level.WARNING);
        String loggerName = "org.jenkinsci.plugins.log_cli.test.higherRoot";
        Logger logger = Logger.getLogger(loggerName);
        config.setTargets(List.of(new StderrLogConfig.Target(loggerName, "FINE")));

        logger.fine("fine-higher-root-175");
        logger.info("info-higher-root-175");
        logger.warning("warn-higher-root-175");

        String stderr = captured.toString(StandardCharsets.UTF_8);
        assertEquals(1, countOccurrences(stderr, "fine-higher-root-175"), stderr);
        assertEquals(1, countOccurrences(stderr, "info-higher-root-175"), stderr);
        assertEquals(1, countOccurrences(stderr, "warn-higher-root-175"), stderr);
    }

    private void verifyNestedTargetsAndParentHandlers(StderrLogConfig config) {
        ByteArrayOutputStream captured = startCapture(Level.INFO);
        String parentName = "org.jenkinsci.plugins.log_cli.test.nested";
        String childName = parentName + ".child";
        Logger child = Logger.getLogger(childName);

        List<LogRecord> nonConsoleRecords = new ArrayList<>();
        Handler spyHandler = new RingBufferLogHandler(16) {
            @Override
            public void publish(LogRecord record) {
                super.publish(record);
                if (childName.equals(record.getLoggerName())) {
                    nonConsoleRecords.add(record);
                }
            }
        };
        spyHandler.setLevel(Level.ALL);
        Logger root = Logger.getLogger("");
        config.setTargets(List.of(
                new StderrLogConfig.Target(parentName, "FINE"), new StderrLogConfig.Target(childName, "FINEST")));
        root.addHandler(spyHandler);
        try {
            child.finest("nested-finest-175");
            child.info("nested-info-175");

            String stderr = captured.toString(StandardCharsets.UTF_8);
            assertEquals(1, countOccurrences(stderr, "nested-finest-175"), stderr);
            assertEquals(1, countOccurrences(stderr, "nested-info-175"), stderr);
            assertEquals(2, nonConsoleRecords.size());
        } finally {
            root.removeHandler(spyHandler);
        }
    }

    private void verifyEmissionWhenParentPropagationIsDisabled(StderrLogConfig config) {
        ByteArrayOutputStream captured = startCapture(Level.INFO);
        String loggerName = "org.jenkinsci.plugins.log_cli.test.noParent";
        Logger logger = Logger.getLogger(loggerName);
        boolean previous = logger.getUseParentHandlers();
        logger.setUseParentHandlers(false);
        try {
            config.setTargets(List.of(new StderrLogConfig.Target(loggerName, "FINE")));

            logger.fine("fine-no-parent-175");
            logger.info("info-no-parent-175");

            String stderr = captured.toString(StandardCharsets.UTF_8);
            assertEquals(1, countOccurrences(stderr, "fine-no-parent-175"), stderr);
            assertEquals(1, countOccurrences(stderr, "info-no-parent-175"), stderr);
        } finally {
            logger.setUseParentHandlers(previous);
        }
    }

    private static ByteArrayOutputStream startCapture(Level rootLevel) {
        testRootConsoleHandler.setLevel(rootLevel);
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        CAPTURED_ERR.set(captured);
        return captured;
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(needle, idx)) != -1) {
            count++;
            idx += needle.length();
        }
        return count;
    }
}
