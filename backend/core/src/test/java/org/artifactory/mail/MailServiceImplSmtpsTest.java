package org.artifactory.mail;

import org.junit.jupiter.api.Test;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/** SMTP over implicit TLS checks that the server certificate belongs to the configured host. */
class MailServiceImplSmtpsTest {

    @Test
    void smtpsVerifiesTheServerHostName() {
        Properties properties = new Properties();

        MailServiceImpl.enableSmtps(properties, 465);

        assertThat(properties)
                .containsEntry("mail.smtp.ssl.checkserveridentity", "true")
                .containsEntry("mail.smtp.socketFactory.class", "javax.net.ssl.SSLSocketFactory")
                .containsEntry("mail.smtp.socketFactory.port", "465")
                .containsEntry("mail.smtp.socketFactory.fallback", "false");
    }
}
