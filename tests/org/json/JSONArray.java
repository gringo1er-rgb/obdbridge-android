package org.json;

import java.util.ArrayList;
import java.util.List;

public class JSONArray {
    private final List<Object> l = new ArrayList<>();
    public JSONArray put(Object o) { l.add(o); return this; }
    @Override public String toString() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < l.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(JSONObject.enc(l.get(i)));
        }
        return sb.append(']').toString();
    }
}
