// Copyright 2021 The Terasology Foundation
// SPDX-License-Identifier: Apache-2.0
package org.terasology.engine.persistence.typeHandling.extensionTypes;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.terasology.engine.core.Uri;
import org.terasology.engine.entitySystem.entity.EntityManager;
import org.terasology.engine.entitySystem.entity.EntityRef;
import org.terasology.engine.entitySystem.entity.internal.EngineEntityManager;
import org.terasology.engine.entitySystem.entity.internal.EntityScope;
import org.terasology.engine.entitySystem.metadata.ComponentFieldMetadata;
import org.terasology.engine.entitySystem.metadata.ComponentMetadata;
import org.terasology.engine.entitySystem.prefab.Prefab;
import org.terasology.engine.math.IntegerRange;
import org.terasology.engine.physics.CollisionGroup;
import org.terasology.engine.world.block.Block;
import org.terasology.engine.world.block.BlockAreac;
import org.terasology.engine.world.block.BlockRegion;
import org.terasology.engine.world.block.family.BlockFamily;
import org.terasology.gestalt.assets.Asset;
import org.terasology.gestalt.assets.ResourceUrn;
import org.terasology.gestalt.entitysystem.component.Component;
import org.terasology.gestalt.entitysystem.event.Event;
import org.terasology.gestalt.naming.Name;
import org.terasology.nui.Colorc;
import org.terasology.nui.UITextureRegion;
import org.terasology.persistence.typeHandling.TypeHandlerLibrary;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * An {@link EntityRef} for an id not registered yet. Retries the lookup on every delegated call until the
 * target, deserialized later in the same batch, exists.
 */
public class ForwardReferenceEntityRef extends EntityRef {
    private static final Logger logger = LoggerFactory.getLogger(ForwardReferenceEntityRef.class);
    private static final int MAX_TRAVERSAL_DEPTH = 32;
    // ClassValue ties each entry to its class, so module classes can still be unloaded on reload.
    private static final ClassValue<List<Field>> RESOLVABLE_FIELDS = new ClassValue<>() {
        @Override
        protected List<Field> computeValue(Class<?> type) {
            return findResolvableFields(type);
        }
    };
    private final EngineEntityManager entityManager;
    private final long id;
    private EntityRef resolved;

    public ForwardReferenceEntityRef(EngineEntityManager entityManager, long id) {
        this.entityManager = entityManager;
        this.id = id;
    }

    private EntityRef resolve() {
        if (resolved == null || !resolved.exists()) {
            EntityRef candidate = entityManager.getEntity(id);
            if (candidate.exists()) {
                resolved = candidate;
            } else {
                return candidate;
            }
        }
        return resolved;
    }

    @Override
    public EntityRef copy() {
        EntityRef target = resolve();
        if (target.exists()) {
            return target.copy();
        }
        // Not resolvable yet - the copy has to stay a forward reference too, or it freezes into
        // "doesn't exist" permanently the moment something copies this ref before its target loads.
        return new ForwardReferenceEntityRef(entityManager, id);
    }

    @Override
    public boolean exists() {
        return resolve().exists();
    }

    @Override
    public boolean isActive() {
        return resolve().isActive();
    }

    @Override
    public void destroy() {
        resolve().destroy();
    }

    @Override
    public <T extends Event> T send(T event) {
        return resolve().send(event);
    }

    @Override
    public long getId() {
        return id;
    }

    @Override
    public boolean isPersistent() {
        return resolve().isPersistent();
    }

    @Override
    public boolean isAlwaysRelevant() {
        return resolve().isAlwaysRelevant();
    }

    @Override
    public void setAlwaysRelevant(boolean alwaysRelevant) {
        resolve().setAlwaysRelevant(alwaysRelevant);
    }

    @Override
    public EntityRef getOwner() {
        return resolve().getOwner();
    }

    @Override
    public void setOwner(EntityRef owner) {
        resolve().setOwner(owner);
    }

    @Override
    public void setScope(EntityScope scope) {
        resolve().setScope(scope);
    }

    @Override
    public void setSectorScope(long maxDelta) {
        resolve().setSectorScope(maxDelta);
    }

    @Override
    public void setSectorScope(long unloadedMaxDelta, long loadedMaxDelta) {
        resolve().setSectorScope(unloadedMaxDelta, loadedMaxDelta);
    }

    @Override
    public EntityScope getScope() {
        return resolve().getScope();
    }

    @Override
    public void invalidate() {
        resolve().invalidate();
    }

    @Override
    public Prefab getParentPrefab() {
        return resolve().getParentPrefab();
    }

    @Override
    public String toFullDescription() {
        return resolve().toFullDescription();
    }

    @Override
    public <T extends Component> T addComponent(T component) {
        return resolve().addComponent(component);
    }

    @Override
    public void removeComponent(Class<? extends Component> componentClass) {
        resolve().removeComponent(componentClass);
    }

    @Override
    public void saveComponent(Component component) {
        resolve().saveComponent(component);
    }

    @Override
    public boolean hasComponent(Class<? extends Component> component) {
        return resolve().hasComponent(component);
    }

    @Override
    public boolean hasAnyComponents(List<Class<? extends Component>> filterComponents) {
        return resolve().hasAnyComponents(filterComponents);
    }

    @Override
    public boolean hasAllComponents(List<Class<? extends Component>> filterComponents) {
        return resolve().hasAllComponents(filterComponents);
    }

    @Override
    public <T extends Component> T getComponent(Class<T> componentClass) {
        return resolve().getComponent(componentClass);
    }

    @Override
    public Iterable<Component> iterateComponents() {
        return resolve().iterateComponents();
    }

    /**
     * Fix-up pass: after a batch of entities has been fully deserialized, replaces every
     * {@link ForwardReferenceEntityRef} stored in component fields (including collections, maps,
     * arrays, {@link Optional}s and nested objects) with the now-resolvable real {@link EntityRef}.
     * This eliminates the per-call {@code exists()} re-lookup overhead that the proxy would otherwise
     * carry for the lifetime of the reference, without firing component-changed events via
     * {@code saveComponent}.
     *
     * <p>Mutable containers are updated in place; an immutable container holding a proxy is replaced
     * by an unmodifiable copy, provided the declared field type accepts one.</p>
     *
     * <p>Call this once at the end of each batch-restore site (EntityRestorer, GlobalStoreLoader,
     * WorldSerializerImpl) after all entities in the session have been deserialized.</p>
     *
     * @param entityManager the entity manager whose component library is used for field inspection
     * @param entities      the set of entities created in this restore session
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void resolveForwardReferences(EngineEntityManager entityManager, Iterable<EntityRef> entities) {
        Map<Object, Object> memo = new IdentityHashMap<>();
        for (EntityRef entity : entities) {
            if (!entity.exists()) {
                continue;
            }
            for (Component component : entity.iterateComponents()) {
                ComponentMetadata metadata = entityManager.getComponentLibrary().getMetadata(component);
                if (metadata == null) {
                    continue;
                }
                for (ComponentFieldMetadata<?, ?> field : (Iterable<ComponentFieldMetadata<?, ?>>) metadata.getFields()) {
                    Field reflectField = field.getField();
                    if (reflectField != null && !isResolvableType(reflectField.getType())) {
                        continue;
                    }
                    Object value = field.getValue(component);
                    Object resolved = resolveValue(entityManager, value, memo, 0);
                    if (resolved != value && (reflectField == null || reflectField.getType().isInstance(resolved))) {
                        ((ComponentFieldMetadata) field).setValue(component, resolved);
                    }
                }
            }
        }
    }

    /**
     * Returns {@code value} with its proxies resolved: the same object when it was updated in place (or
     * nothing changed), a different object when it had to be replaced. {@code memo} maps each visited
     * container to its result, which both stops cycles and gives a container shared by several fields the
     * same replacement everywhere.
     */
    @SuppressWarnings("unchecked")
    private static Object resolveValue(EngineEntityManager entityManager, Object value, Map<Object, Object> memo,
                                       int depth) {
        if (value == null) {
            return null;
        }
        if (value instanceof ForwardReferenceEntityRef) {
            ForwardReferenceEntityRef fref = (ForwardReferenceEntityRef) value;
            EntityRef real = entityManager.getEntity(fref.id);
            return real.exists() ? real : value;
        }
        if (depth >= MAX_TRAVERSAL_DEPTH || value instanceof EntityRef || isLeafType(value.getClass())) {
            return value;
        }
        if (value instanceof Optional<?>) {
            Optional<?> optional = (Optional<?>) value;
            if (optional.isPresent()) {
                Object inner = optional.get();
                Object resolvedInner = resolveValue(entityManager, inner, memo, depth + 1);
                if (resolvedInner != inner) {
                    return Optional.of(resolvedInner);
                }
            }
            return value;
        }
        if (memo.containsKey(value)) {
            return memo.get(value);
        }
        memo.put(value, value);
        int nextDepth = depth + 1;
        Object result = value;
        if (value instanceof List<?>) {
            result = resolveList(entityManager, (List<Object>) value, memo, nextDepth);
        } else if (value instanceof Collection<?>) {
            result = resolveCollection(entityManager, (Collection<Object>) value, memo, nextDepth);
        } else if (value instanceof Map<?, ?>) {
            result = resolveMap(entityManager, (Map<Object, Object>) value, memo, nextDepth);
        } else if (value.getClass().isArray() && !value.getClass().getComponentType().isPrimitive()) {
            resolveArray(entityManager, (Object[]) value, memo, nextDepth);
        } else if (!isJdkOrExternalLeafPackage(value.getClass())) {
            resolveObjectFields(entityManager, value, memo, nextDepth);
        }
        memo.put(value, result);
        return result;
    }

    /** The resolved items, or {@code null} when none of them changed. */
    private static List<Object> resolveAll(EngineEntityManager entityManager, Collection<Object> items,
                                           Map<Object, Object> memo, int depth) {
        List<Object> updated = new ArrayList<>(items.size());
        boolean changed = false;
        for (Object item : items) {
            Object resolved = resolveValue(entityManager, item, memo, depth);
            changed |= resolved != item;
            updated.add(resolved);
        }
        return changed ? updated : null;
    }

    private static Object resolveList(EngineEntityManager entityManager, List<Object> list, Map<Object, Object> memo,
                                      int depth) {
        List<Object> original = new ArrayList<>(list);
        List<Object> updated = resolveAll(entityManager, original, memo, depth);
        if (updated == null) {
            return list;
        }
        try {
            setAll(list, updated);
            return list;
        } catch (UnsupportedOperationException e) {
            return Collections.unmodifiableList(updated);
        } catch (RuntimeException e) {
            logger.warn("Could not store resolved entity references in {}; restoring the original contents",
                    list.getClass().getName(), e);
            try {
                setAll(list, original);
            } catch (RuntimeException restoreFailure) {
                logger.warn("Could not restore the original contents of {}", list.getClass().getName(), restoreFailure);
            }
            return list;
        }
    }

    private static void setAll(List<Object> list, List<Object> items) {
        ListIterator<Object> iterator = list.listIterator();
        for (Object item : items) {
            iterator.next();
            iterator.set(item);
        }
    }

    private static Object resolveCollection(EngineEntityManager entityManager, Collection<Object> collection,
                                            Map<Object, Object> memo, int depth) {
        List<Object> original = new ArrayList<>(collection);
        List<Object> updated = resolveAll(entityManager, original, memo, depth);
        if (updated == null) {
            return collection;
        }
        try {
            collection.removeIf(item -> false);
        } catch (UnsupportedOperationException e) {
            return collection instanceof Set
                    ? Collections.unmodifiableSet(new LinkedHashSet<>(updated))
                    : Collections.unmodifiableCollection(updated);
        }
        try {
            // Probe before clearing: views such as Map.keySet() clear fine but reject add.
            collection.add(original.get(0));
            collection.clear();
        } catch (RuntimeException e) {
            logger.warn("Cannot refill {}; leaving its entity references unresolved", collection.getClass().getName(), e);
            return collection;
        }
        try {
            collection.addAll(updated);
        } catch (RuntimeException e) {
            logger.warn("Could not store resolved entity references in {}; restoring the original contents",
                    collection.getClass().getName(), e);
            collection.clear();
            collection.addAll(original);
        }
        return collection;
    }

    private static Object resolveMap(EngineEntityManager entityManager, Map<Object, Object> map,
                                     Map<Object, Object> memo, int depth) {
        List<Map.Entry<Object, Object>> original = new ArrayList<>(map.size());
        List<Map.Entry<Object, Object>> updated = new ArrayList<>(map.size());
        boolean changed = false;
        for (Map.Entry<Object, Object> entry : map.entrySet()) {
            Object key = entry.getKey();
            Object value = entry.getValue();
            Object resolvedKey = resolveValue(entityManager, key, memo, depth);
            Object resolvedValue = resolveValue(entityManager, value, memo, depth);
            changed |= resolvedKey != key || resolvedValue != value;
            original.add(new AbstractMap.SimpleEntry<>(key, value));
            updated.add(new AbstractMap.SimpleEntry<>(resolvedKey, resolvedValue));
        }
        if (!changed) {
            return map;
        }
        try {
            map.clear();
        } catch (UnsupportedOperationException e) {
            Map<Object, Object> copy = new LinkedHashMap<>();
            updated.forEach(entry -> copy.put(entry.getKey(), entry.getValue()));
            return Collections.unmodifiableMap(copy);
        }
        try {
            updated.forEach(entry -> map.put(entry.getKey(), entry.getValue()));
        } catch (RuntimeException e) {
            logger.warn("Could not store resolved entity references in {}; restoring the original contents",
                    map.getClass().getName(), e);
            map.clear();
            original.forEach(entry -> map.put(entry.getKey(), entry.getValue()));
        }
        return map;
    }

    private static void resolveArray(EngineEntityManager entityManager, Object[] array, Map<Object, Object> memo,
                                     int depth) {
        Class<?> componentType = array.getClass().getComponentType();
        for (int i = 0; i < array.length; i++) {
            Object resolved = resolveValue(entityManager, array[i], memo, depth);
            if (resolved != array[i] && componentType.isInstance(resolved)) {
                array[i] = resolved;
            }
        }
    }

    private static void resolveObjectFields(EngineEntityManager entityManager, Object target,
                                            Map<Object, Object> memo, int depth) {
        for (Field field : RESOLVABLE_FIELDS.get(target.getClass())) {
            try {
                Object value = field.get(target);
                Object resolved = resolveValue(entityManager, value, memo, depth);
                if (resolved != value && !Modifier.isFinal(field.getModifiers())
                        && field.getType().isInstance(resolved)) {
                    field.set(target, resolved);
                }
            } catch (IllegalAccessException ignored) {
                // Skip inaccessible fields
            }
        }
    }

    private static List<Field> findResolvableFields(Class<?> type) {
        List<Field> fields = new ArrayList<>();
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            if (isJdkOrExternalLeafPackage(current) || isLeafType(current)) {
                break;
            }
            for (Field field : current.getDeclaredFields()) {
                int mods = field.getModifiers();
                if (Modifier.isStatic(mods) || Modifier.isTransient(mods)) {
                    continue;
                }
                if (!isResolvableType(field.getType())) {
                    continue;
                }
                if (field.trySetAccessible()) {
                    fields.add(field);
                }
            }
        }
        return fields;
    }

    private static boolean isResolvableType(Class<?> type) {
        if (type == null) {
            return false;
        }
        if (EntityRef.class.isAssignableFrom(type) || Object.class.equals(type) || Optional.class.equals(type)) {
            return true;
        }
        if (Collection.class.isAssignableFrom(type) || Map.class.isAssignableFrom(type)) {
            return true;
        }
        if (type.isArray()) {
            return !type.getComponentType().isPrimitive() && isResolvableType(type.getComponentType());
        }
        return !isLeafType(type) && !isJdkOrExternalLeafPackage(type);
    }

    private static boolean isLeafType(Class<?> type) {
        if (type.isPrimitive() || type.isEnum()) {
            return true;
        }
        if (Asset.class.isAssignableFrom(type)
                || Block.class.isAssignableFrom(type)
                || BlockFamily.class.isAssignableFrom(type)
                || EntityManager.class.isAssignableFrom(type)
                || TypeHandlerLibrary.class.isAssignableFrom(type)
                || CollisionGroup.class.isAssignableFrom(type)
                || UITextureRegion.class.isAssignableFrom(type)
                || Name.class.isAssignableFrom(type)
                || ResourceUrn.class.isAssignableFrom(type)
                || Uri.class.isAssignableFrom(type)
                || Colorc.class.isAssignableFrom(type)
                || BlockRegion.class.isAssignableFrom(type)
                || BlockAreac.class.isAssignableFrom(type)
                || IntegerRange.class.isAssignableFrom(type)) {
            return true;
        }
        Package pkg = type.getPackage();
        if (pkg == null) {
            return false;
        }
        String name = pkg.getName();
        return name.startsWith("java.lang")
                || name.startsWith("java.time")
                || name.startsWith("java.math")
                || name.equals("org.joml")
                || name.startsWith("org.joml.");
    }

    private static boolean isJdkOrExternalLeafPackage(Class<?> type) {
        Package pkg = type.getPackage();
        if (pkg == null) {
            return false;
        }
        String name = pkg.getName();
        return name.startsWith("java.")
                || name.startsWith("javax.")
                || name.startsWith("sun.")
                || name.startsWith("jdk.")
                || name.equals("org.joml")
                || name.startsWith("org.joml.");
    }
}
