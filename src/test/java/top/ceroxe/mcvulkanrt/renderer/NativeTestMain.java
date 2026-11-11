package top.ceroxe.mcvulkanrt.renderer;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import javax.xml.stream.*;
import org.junit.platform.launcher.core.*;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import static org.junit.platform.engine.discovery.DiscoverySelectors.*;
import static org.junit.platform.launcher.TagFilter.includeTags;

/** Runs JUnit inside rtrenderer_jvm_host.exe, after all build processes exit. */
public final class NativeTestMain {
    private NativeTestMain() { }
    public static void main(String[] args) throws Exception {
        if(args.length<2)throw new IllegalArgumentException("Expected report directory and test class roots");
        var report=Path.of(args[0]);Files.createDirectories(report);
        var builder=LauncherDiscoveryRequestBuilder.request().filters(includeTags("native"))
            .configurationParameter("junit.jupiter.execution.parallel.enabled","false");
        String selected=System.getProperty("mcvulkanrt.nativeTestClasses","");
        if(selected.isBlank()) {
            var roots=new LinkedHashSet<Path>();for(int i=1;i<args.length;i++)roots.add(Path.of(args[i]));
            builder.selectors(selectClasspathRoots(roots));
        } else for(String name:selected.split(","))builder.selectors(selectClass(name.trim()));
        var listener=new SummaryGeneratingListener();var launcher=LauncherFactory.create();
        launcher.registerTestExecutionListeners(listener);launcher.execute(builder.build());
        var summary=listener.getSummary();
        try(var writer=Files.newBufferedWriter(report.resolve("summary.txt"),StandardCharsets.UTF_8)) {
            var out=new PrintWriter(writer);summary.printTo(out);summary.printFailuresTo(out);out.flush();
        }
        summary.printTo(new PrintWriter(System.out,true));summary.printFailuresTo(new PrintWriter(System.out,true));
        try(var output=Files.newOutputStream(report.resolve("native-tests.xml"))) {
            var xml=XMLOutputFactory.newFactory().createXMLStreamWriter(output,"UTF-8");
            xml.writeStartDocument("UTF-8","1.0");xml.writeStartElement("testsuite");
            xml.writeAttribute("name","MCVulkanRT API 8 native regression");
            xml.writeAttribute("tests",Long.toString(summary.getTestsFoundCount()));
            xml.writeAttribute("failures",Long.toString(summary.getTotalFailureCount()));
            xml.writeAttribute("skipped",Long.toString(summary.getTestsSkippedCount()));
            for(var failure:summary.getFailures()) {
                xml.writeStartElement("testcase");xml.writeAttribute("name",failure.getTestIdentifier().getDisplayName());
                xml.writeStartElement("failure");xml.writeAttribute("type",failure.getException().getClass().getName());
                var stack=new StringWriter();failure.getException().printStackTrace(new PrintWriter(stack));xml.writeCharacters(stack.toString());
                xml.writeEndElement();xml.writeEndElement();
            }
            xml.writeEndElement();xml.writeEndDocument();xml.close();
        }
        if(summary.getTestsFoundCount()==0||summary.getTestsSucceededCount()!=summary.getTestsFoundCount()
                ||summary.getTotalFailureCount()!=0)System.exit(1);
    }
}
