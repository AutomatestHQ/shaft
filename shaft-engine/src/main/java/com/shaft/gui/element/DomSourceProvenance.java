package com.shaft.gui.element;

import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Optional;

/**
 * Immutable DOM-to-source AST provenance record extracted without mutating the page DOM
 * (Onlook clean-room pattern for OculiX 4.0 &amp; failure RCA, #8611 / #8613).
 *
 * @param filePath      source file path or raw {@code data-oid}
 * @param lineNumber    1-based source line number ({@code 0} when unavailable)
 * @param columnNumber  1-based source column number ({@code 0} when unavailable)
 * @param componentName framework component display name
 * @param sourceKind    {@code "data-oid"}, {@code "react-fiber"}, {@code "vue-sfc"}, or {@code "angular"}
 */
public record DomSourceProvenance(
        String filePath,
        int lineNumber,
        int columnNumber,
        String componentName,
        String sourceKind) {

    /**
     * Read-only JS probe inspecting existing build-time attributes or dev Fiber/VNode/Angular
     * metadata with ZERO DOM mutation (never writes attributes or injects persistent globals).
     */
    public static final String READ_ONLY_PROVENANCE_JS = """
            (function(el) {
              if (!el) return null;
              const oid = el.getAttribute && (el.getAttribute('data-oid') || el.getAttribute('data-source-loc'));
              if (oid) return { rawOid: oid, sourceKind: 'data-oid' };
              const fiberKey = Object.keys(el).find(k => k.startsWith('__reactFiber$'));
              if (fiberKey) {
                let cur = el[fiberKey];
                let hops = 0;
                while (cur && hops < 256) {
                  hops++;
                  if (cur._debugSource) {
                    return {
                      filePath: cur._debugSource.fileName || '',
                      lineNumber: cur._debugSource.lineNumber || 0,
                      columnNumber: cur._debugSource.columnNumber || 0,
                      componentName: (cur.type && (cur.type.displayName || cur.type.name)) || '',
                      sourceKind: 'react-fiber'
                    };
                  }
                  cur = cur._debugOwner || cur.return;
                }
              }
              const vueComp = el.__vueParentComponent || (el.__vnode && el.__vnode.component);
              const vueFile = vueComp && vueComp.type && vueComp.type.__file;
              if (vueFile) {
                return {
                  filePath: vueFile,
                  lineNumber: 0,
                  columnNumber: 0,
                  componentName: (vueComp.type && vueComp.type.name) || '',
                  sourceKind: 'vue-sfc'
                };
              }
              if (typeof window !== 'undefined' && window.ng && typeof window.ng.getComponent === 'function') {
                const ngComp = window.ng.getComponent(el);
                if (ngComp && ngComp.constructor && ngComp.constructor.name) {
                  return {
                    filePath: ngComp.constructor.name,
                    lineNumber: 0,
                    columnNumber: 0,
                    componentName: ngComp.constructor.name,
                    sourceKind: 'angular'
                  };
                }
              }
              return null;
            })(arguments[0]);
            """;

    /**
     * Parses a raw JS object map returned by {@link #READ_ONLY_PROVENANCE_JS} into a typed record.
     *
     * @param raw JS execution result
     * @return parsed provenance when a non-blank file path or {@code data-oid} was present
     */
    public static Optional<DomSourceProvenance> fromJsMap(@Nullable Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            return Optional.empty();
        }
        String file = readFileOrOid(map);
        if (file.isEmpty()) {
            return Optional.empty();
        }
        int line = map.get("lineNumber") instanceof Number n ? Math.max(0, n.intValue()) : 0;
        int col = map.get("columnNumber") instanceof Number n ? Math.max(0, n.intValue()) : 0;
        String comp = map.get("componentName") == null ? "" : String.valueOf(map.get("componentName")).trim();
        String kind = map.get("sourceKind") == null ? "unknown" : String.valueOf(map.get("sourceKind")).trim();
        return Optional.of(new DomSourceProvenance(file, line, col, comp, kind));
    }

    /** Formats provenance as {@code file:line:col} (or {@code file} when line is 0). */
    public String locationLabel() {
        if (lineNumber <= 0) {
            return filePath;
        }
        return columnNumber > 0
                ? filePath + ":" + lineNumber + ":" + columnNumber
                : filePath + ":" + lineNumber;
    }

    private static String readFileOrOid(Map<?, ?> map) {
        Object fp = map.get("filePath");
        if (fp != null && !String.valueOf(fp).isBlank()) {
            return String.valueOf(fp).trim();
        }
        Object oid = map.get("rawOid");
        return oid == null ? "" : String.valueOf(oid).trim();
    }
}
