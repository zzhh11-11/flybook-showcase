package com.flight.gateway.config;

import ch.qos.logback.core.ContextBase;
import ch.qos.logback.core.util.OptionHelper;
import com.flight.gateway.log.RegexFieldValueMasker;
import java.io.InputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;

import static org.junit.jupiter.api.Assertions.*;

class GatewayLogMaskingTest {
    @Test
    void bothAppendersMaskSecretsAfterLogbackPropertySubstitution() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/logback-spring.xml")) {
            assertNotNull(in);
            var xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(in);
            var decorators = xml.getElementsByTagName("jsonGeneratorDecorator");
            assertEquals(2, decorators.getLength());
            var context = new ContextBase();
            for (int i = 0; i < decorators.getLength(); i++) {
                var rules = ((Element) decorators.item(i)).getElementsByTagName("valueMasker");
                Object value = "route=PEK-SHA \"password\":\"test_value\" Authorization: Bearer sample_value token=third_value}";
                for (int j = 0; j < rules.getLength(); j++) {
                    Element rule = (Element) rules.item(j);
                    var masker = new RegexFieldValueMasker();
                    String pattern = rule.getElementsByTagName("pattern").item(0).getTextContent();
                    masker.setPattern(OptionHelper.substVars(pattern, context));
                    masker.setReplacement(rule.getElementsByTagName("replacement").item(0).getTextContent());
                    value = masker.mask(null, value);
                }
                assertEquals("route=PEK-SHA \"password\":\"***\" Authorization: *** token=***}", value);
            }
        }
    }
}
