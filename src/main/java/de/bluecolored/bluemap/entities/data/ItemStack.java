package de.bluecolored.bluemap.entities.data;

import de.bluecolored.bluemap.core.util.Key;
import lombok.Data;

import java.util.Map;

@Data
public class ItemStack {
    private Key id;
    private int count;
    private Map<String, Object> components;
}
