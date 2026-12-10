/*
 * This file is part of BlueMap, licensed under the MIT License (MIT).
 *
 * Copyright (c) Blue (Lukas Rieger) <https://bluecolored.de>
 * Copyright (c) contributors
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package de.bluecolored.bluemap.entities.entity;

import de.bluecolored.bluemap.core.world.mca.entity.MCAEntity;
import de.bluecolored.bluemap.entities.data.EquipmentData;
import de.bluecolored.bluenbt.NBTName;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;

import java.util.List;

@Getter
@EqualsAndHashCode(callSuper = true)
@ToString
@SuppressWarnings("FieldMayBeFinal")
public class ArmorStand extends MCAEntity {

    @NBTName("Small") boolean small;
    @NBTName("ShowArms") boolean showArms;
    @NBTName("NoBasePlate") boolean noBasePlate;
    @NBTName("Invisible") boolean invisible;
    @NBTName("Marker") boolean marker;
    @NBTName("Pose") Pose pose;
    @NBTName("equipment") EquipmentData equipment;
    @NBTName("attributes") List<Attribute> attributes = List.of();

    /**
     * The minecraft:scale attribute, which vanilla applies to the whole stand and everything it holds. Computed like vanilla's
     * AttributeInstance: base plus add_value modifiers, then add_multiplied_base, then add_multiplied_total, clamped to 1/16..16.
     */
    public float getScale() {
        if (attributes == null) return 1f;
        for (Attribute attribute : attributes) {
            if (!"minecraft:scale".equals(attribute.id) && !"scale".equals(attribute.id)) continue;
            List<Modifier> modifiers = attribute.modifiers == null ? List.of() : attribute.modifiers;
            double base = attribute.base;
            for (Modifier m : modifiers)
                if ("add_value".equals(m.operation)) base += m.amount;
            double value = base;
            for (Modifier m : modifiers)
                if ("add_multiplied_base".equals(m.operation)) value += base * m.amount;
            for (Modifier m : modifiers)
                if ("add_multiplied_total".equals(m.operation)) value *= 1 + m.amount;
            return (float) Math.max(0.0625, Math.min(16.0, value));
        }
        return 1f;
    }

    @ToString
    public static class Attribute {
        @NBTName("id") String id;
        @NBTName("base") double base = 1;
        @NBTName("modifiers") List<Modifier> modifiers = List.of();
    }

    @ToString
    public static class Modifier {
        @NBTName("amount") double amount;
        @NBTName("operation") String operation;
    }

    /** limb rotations in degrees, a missing entry means vanilla's default pose for that limb */
    @Getter
    @ToString
    public static class Pose {
        @NBTName("Head") float[] head;
        @NBTName("Body") float[] body;
        @NBTName("LeftArm") float[] leftArm;
        @NBTName("RightArm") float[] rightArm;
        @NBTName("LeftLeg") float[] leftLeg;
        @NBTName("RightLeg") float[] rightLeg;
    }
}
