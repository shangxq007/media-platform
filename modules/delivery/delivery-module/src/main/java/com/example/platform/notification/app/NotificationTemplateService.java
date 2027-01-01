package com.example.platform.notification.app;

import static com.example.platform.typedschema.jooq.generated.notification.tables.NotificationTemplate.NOTIFICATION_TEMPLATE;

import com.example.platform.notification.domain.NotificationTemplate;
import org.jooq.DSLContext;
import org.springframework.stereotype.Service;

@Service
public class NotificationTemplateService {
    private final DSLContext dsl;
    public NotificationTemplateService(DSLContext dsl) { this.dsl = dsl; }

    public void ensureTemplate(NotificationTemplate template) {
        var t = NOTIFICATION_TEMPLATE;
        dsl.insertInto(t)
                .columns(t.TEMPLATE_CODE, t.CHANNEL, t.LOCALE, t.VERSION, t.SUBJECT_TEMPLATE, t.BODY_TEMPLATE)
                .values(template.templateCode().name(), template.channel().name(), template.locale(),
                        template.version(), template.subjectTemplate(), template.bodyTemplate())
                .onConflict(t.TEMPLATE_CODE, t.CHANNEL, t.LOCALE, t.VERSION)
                .doNothing()
                .execute();
    }
}
