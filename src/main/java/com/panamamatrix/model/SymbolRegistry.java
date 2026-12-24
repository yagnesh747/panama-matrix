package com.panamamatrix.model;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Maps ticker symbols to compact integer IDs ({@code 0..N-1}) so market data events
 * avoid {@link String} allocations and pointer chasing on the hot path.
 */
public final class SymbolRegistry {

    private final String[] idToSymbol;
    private final Map<String, Integer> symbolToId;

    public SymbolRegistry(List<String> symbols) {
        if (symbols == null || symbols.isEmpty()) {
            throw new IllegalArgumentException("Symbol list must not be null or empty");
        }
        this.idToSymbol = new String[symbols.size()];
        this.symbolToId = new HashMap<>(symbols.size() * 2);
        for (int i = 0; i < symbols.size(); i++) {
            String sym = symbols.get(i);
            if (sym == null || sym.isBlank()) {
                throw new IllegalArgumentException("Symbol at index " + i + " must not be blank");
            }
            if (symbolToId.containsKey(sym)) {
                throw new IllegalArgumentException("Duplicate symbol: " + sym);
            }
            idToSymbol[i] = sym;
            symbolToId.put(sym, i);
        }
    }

    public int idOf(String symbol) {
        Integer id = symbolToId.get(symbol);
        if (id == null) {
            throw new IllegalArgumentException("Unknown symbol: " + symbol);
        }
        return id;
    }

    public String symbolOf(int symbolId) {
        if (symbolId < 0 || symbolId >= idToSymbol.length) {
            throw new IndexOutOfBoundsException("symbolId out of range: " + symbolId);
        }
        return idToSymbol[symbolId];
    }

    public int size() {
        return idToSymbol.length;
    }
}
