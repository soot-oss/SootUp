package sootup.callgraph.implicit;

/*-
 * #%L
 * Soot - a J*va Optimization Framework
 * %%
 * Copyright (C) 2026 Hazem Gamal and others
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation, either version 2.1 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Lesser Public License for more details.
 *
 * You should have received a copy of the GNU General Lesser Public
 * License along with this program.  If not, see
 * <http://www.gnu.org/licenses/lgpl-2.1.html>.
 * #L%
 */

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import sootup.core.IdentifierFactory;
import sootup.core.signatures.MethodSignature;
import sootup.core.signatures.MethodSubSignature;
import sootup.core.types.ClassType;

/**
 * Reads {@link ImplicitCall} rules from the virtual edges format of Soot ({@code
 * virtualedges.xml}). Each {@code edge} element becomes one rule. Supported targets are {@code
 * direct} targets on the receiver ({@code target-position="base"}) or on an argument ({@code
 * target-position="argument"}), with optional {@code declaringclass} and {@code parameterMappings},
 * and {@code indirect} targets with nested {@code direct} targets. Other targets, e.g. {@code
 * deferred} ones, are skipped.
 *
 * <p>As in Soot's {@code VirtualEdgesSummaries}, a rule whose source does not say how it is invoked
 * ({@code invoketype="instance"} or {@code "static"}) is skipped.
 */
public final class SootVirtualEdgesReader {

  private static final Logger logger = LoggerFactory.getLogger(SootVirtualEdgesReader.class);

  private SootVirtualEdgesReader() {}

  /**
   * Reads the rules from the given stream
   *
   * @param in the XML document
   * @param identifierFactory the factory for the signatures of the rules
   * @return the rules
   * @throws IOException if the document cannot be read or parsed
   */
  @NonNull
  public static List<ImplicitCall> read(
      @NonNull InputStream in, @NonNull IdentifierFactory identifierFactory) throws IOException {
    Document document;
    try {
      DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
      factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      document = factory.newDocumentBuilder().parse(in);
    } catch (ParserConfigurationException | SAXException e) {
      throw new IOException("Could not parse the virtual edges", e);
    }

    List<ImplicitCall> rules = new ArrayList<>();
    int withoutInvokeType = 0;
    for (Element edge : children(document.getDocumentElement(), "edge")) {
      Element source = first(edge, "source");
      Element targets = first(edge, "targets");
      if (source == null || targets == null) {
        continue;
      }
      String invokeType = source.getAttribute("invoketype");
      if (!"instance".equals(invokeType) && !"static".equals(invokeType)) {
        // TODO: Soot ignores these rules as well. Soot's virtualedges.xml has about 7,840 generated
        // rules without invoketype (soot-oss/soot commit bbbfb2e6bb5), e.g., that
        // StringBuilder.append(Object) calls toString() on its argument, so they have never been
        // applied. Revisit once Soot decides whether they should be active.
        withoutInvokeType++;
        continue;
      }
      boolean isStatic = "static".equals(invokeType);
      MethodSignature sourceSignature;
      if (source.hasAttribute("signature")) {
        sourceSignature = identifierFactory.parseMethodSignature(source.getAttribute("signature"));
      } else {
        sourceSignature =
            identifierFactory.getMethodSignature(
                identifierFactory.getClassType(source.getAttribute("declaringclass")),
                identifierFactory.parseMethodSubSignature(source.getAttribute("subsignature")));
      }

      List<ImplicitCallTarget> callTargets = new ArrayList<>();
      for (Element target : children(targets, null)) {
        switch (target.getTagName()) {
          case "direct" -> callTargets.add(direct(target, identifierFactory));
          case "indirect" -> {
            List<ImplicitCallTarget.Direct> nested = new ArrayList<>();
            for (Element inner : children(target, "direct")) {
              nested.add(direct(inner, identifierFactory));
            }
            callTargets.add(
                new ImplicitCallTarget.Indirect(
                    position(target),
                    identifierFactory.parseMethodSubSignature(target.getAttribute("subsignature")),
                    nested));
          }
          default ->
              logger.debug("Skipping unsupported virtual edge target {}", target.getTagName());
        }
      }
      if (!callTargets.isEmpty()) {
        rules.add(new ImplicitCall(sourceSignature, isStatic, callTargets));
      }
    }
    if (withoutInvokeType > 0) {
      logger.debug("Skipped {} virtual edges without invoketype, as Soot does", withoutInvokeType);
    }
    return rules;
  }

  private static ImplicitCallTarget.Direct direct(
      Element target, IdentifierFactory identifierFactory) {
    MethodSubSignature subSignature =
        identifierFactory.parseMethodSubSignature(target.getAttribute("subsignature"));
    ClassType declaringClass =
        target.hasAttribute("declaringclass")
            ? identifierFactory.getClassType(target.getAttribute("declaringclass"))
            : null;
    Map<Integer, Integer> parameterMapping = new HashMap<>();
    Element mappings = first(target, "parameterMappings");
    if (mappings != null) {
      for (Element mapping : children(mappings, "direct")) {
        parameterMapping.put(
            Integer.parseInt(mapping.getAttribute("sourceIdx")),
            Integer.parseInt(mapping.getAttribute("targetIdx")));
      }
    }
    return new ImplicitCallTarget.Direct(
        position(target), subSignature, declaringClass, parameterMapping);
  }

  private static int position(Element target) {
    if ("argument".equals(target.getAttribute("target-position"))) {
      return Integer.parseInt(target.getAttribute("index"));
    }
    return ImplicitCallTarget.RECEIVER;
  }

  private static Element first(Element parent, String tagName) {
    List<Element> elements = children(parent, tagName);
    return elements.isEmpty() ? null : elements.get(0);
  }

  /** The child elements with the given tag name, or all child elements if the name is null */
  private static List<Element> children(Element parent, String tagName) {
    List<Element> elements = new ArrayList<>();
    NodeList nodes = parent.getChildNodes();
    for (int i = 0; i < nodes.getLength(); i++) {
      Node node = nodes.item(i);
      if (node instanceof Element element
          && (tagName == null || tagName.equals(element.getTagName()))) {
        elements.add(element);
      }
    }
    return elements;
  }
}
