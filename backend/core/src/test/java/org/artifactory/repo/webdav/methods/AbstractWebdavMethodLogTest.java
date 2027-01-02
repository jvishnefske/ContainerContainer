package org.artifactory.repo.webdav.methods;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.artifactory.api.request.ArtifactoryResponse;
import org.artifactory.request.ArtifactoryRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** The debug log of a WebDAV request body serializes the parsed document with external access switched off. */
class AbstractWebdavMethodLogTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(AbstractWebdavMethod.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private Level previousLevel;

    private final AbstractWebdavMethod method = new AbstractWebdavMethod() {
        @Override
        public boolean canHandle(String name) {
            return false;
        }

        @Override
        public void handle(ArtifactoryRequest request, ArtifactoryResponse response) {
            // not used
        }

        @Override
        public String getName() {
            return "test";
        }
    };

    @BeforeEach
    void captureDebugLog() {
        previousLevel = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void restoreLog() {
        logger.detachAppender(appender);
        logger.setLevel(previousLevel);
    }

    @Test
    void logsTheRequestBody() throws Exception {
        String body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><D:lockinfo xmlns:D=\"DAV:\"><D:owner>A</D:owner>"
                + "</D:lockinfo>";
        Document document = method.getDocumentBuilder()
                .parse(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));

        method.logWebdavRequest(document);

        assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage)
                .anySatisfy(message -> assertThat(message).startsWith("Webdav request body:")
                        .contains("lockinfo").contains(">A<"));
    }
}
