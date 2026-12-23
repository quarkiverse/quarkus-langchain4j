package io.quarkiverse.langchain4j.hibernate.deployment;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Default;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManagerFactory;

import org.hibernate.boot.spi.AdditionalMappingContributor;
import org.hibernate.cfg.SchemaToolingSettings;
import org.hibernate.jpa.HibernateHints;
import org.hibernate.tool.schema.Action;
import org.jboss.jandex.AnnotationInstance;
import org.jboss.jandex.AnnotationTarget;
import org.jboss.jandex.AnnotationValue;
import org.jboss.jandex.ClassInfo;
import org.jboss.jandex.ClassType;
import org.jboss.jandex.DotName;
import org.jboss.jandex.FieldInfo;
import org.jboss.jandex.MethodInfo;
import org.jboss.jandex.ParameterizedType;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.hibernate.DatabaseKind;
import dev.langchain4j.store.embedding.hibernate.DistanceFunction;
import dev.langchain4j.store.embedding.hibernate.EmbeddedText;
import dev.langchain4j.store.embedding.hibernate.Embedding;
import dev.langchain4j.store.embedding.hibernate.EmbeddingEntity;
import dev.langchain4j.store.embedding.hibernate.HibernateEmbeddingStore;
import dev.langchain4j.store.embedding.hibernate.MetadataAttribute;
import dev.langchain4j.store.embedding.hibernate.UnmappedMetadata;
import io.agroal.api.AgroalPoolInterceptor;
import io.quarkiverse.langchain4j.EmbeddingStoreName;
import io.quarkiverse.langchain4j.deployment.EmbeddingStoreBuildItem;
import io.quarkiverse.langchain4j.hibernate.runtime.DynamicEmbeddingStoreAdditionalMappingContributor;
import io.quarkiverse.langchain4j.hibernate.runtime.HibernateEmbeddingStoreRecorder;
import io.quarkiverse.langchain4j.hibernate.runtime.SetupVectorConfigAgroalPoolInterceptor;
import io.quarkus.agroal.DataSource;
import io.quarkus.arc.deployment.SyntheticBeanBuildItem;
import io.quarkus.arc.processor.DotNames;
import io.quarkus.datasource.common.runtime.DataSourceUtil;
import io.quarkus.datasource.deployment.spi.DataSourceDbKindResolverBuildItem;
import io.quarkus.datasource.runtime.DataSourceBuildTimeConfig;
import io.quarkus.datasource.runtime.DataSourcesBuildTimeConfig;
import io.quarkus.deployment.Capabilities;
import io.quarkus.deployment.Capability;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.annotations.ExecutionTime;
import io.quarkus.deployment.annotations.Record;
import io.quarkus.deployment.builditem.FeatureBuildItem;
import io.quarkus.deployment.builditem.GeneratedResourceBuildItem;
import io.quarkus.deployment.builditem.IndexDependencyBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ReflectiveMethodBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ServiceProviderBuildItem;
import io.quarkus.hibernate.orm.PersistenceUnit;
import io.quarkus.hibernate.orm.deployment.PersistenceUnitDescriptorBuildItem;
import io.quarkus.hibernate.orm.deployment.PersistenceXmlDescriptorBuildItem;
import io.quarkus.hibernate.orm.deployment.model.JpaModelIndexBuildItem;
import io.quarkus.hibernate.orm.deployment.spi.AdditionalPersistenceUnitBuildItem;
import io.quarkus.hibernate.orm.deployment.spi.JpaModelPersistenceUnitMappingBuildItem;
import io.quarkus.runtime.configuration.ConfigurationException;
import io.quarkus.runtime.util.ProgrammingParadigm;
import io.quarkus.runtime.util.Reason;

class HibernateEmbeddingStoreProcessor {

    private static final DotName AGROAL_POOL_INTERCEPTOR = DotName.createSimple(AgroalPoolInterceptor.class);
    private static final DotName SETUP_VECTOR_CONFIG_AGROAL_POOL_INTERCEPTOR = DotName
            .createSimple(SetupVectorConfigAgroalPoolInterceptor.class);
    private static final DotName HIBERNATE_EMBEDDING_STORE = DotName.createSimple(HibernateEmbeddingStore.class);
    private static final DotName EMBEDDING_ENTITY = DotName.createSimple(EmbeddingEntity.class);
    private static final DotName ENTITY = DotName.createSimple(Entity.class);
    private static final DotName EMBEDDING = DotName.createSimple(Embedding.class);
    private static final DotName EMBEDDING_VECTOR = DotName
            .createSimple("dev.langchain4j.store.embedding.hibernate.EmbeddingVector");
    private static final DotName EMBEDDED_TEXT = DotName.createSimple(EmbeddedText.class);
    private static final DotName UNMAPPED_METADATA = DotName.createSimple(UnmappedMetadata.class);
    private static final DotName METADATA_ATTRIBUTE = DotName.createSimple(MetadataAttribute.class);

    private static final String DEFAULT_DYNAMIC_PU_NAME = "<langchain4j-hibernate-dynamic-default>";
    private static final String FEATURE = "langchain4j-hibernate";
    private static final String MAPPINGS_FILE = "META-INF/langchain4j-hibernate-dynamic-mappings.xml";

    @BuildStep
    FeatureBuildItem feature() {
        return new FeatureBuildItem(FEATURE);
    }

    @BuildStep
    void indexDependencies(BuildProducer<IndexDependencyBuildItem> producer) {
        producer.produce(new IndexDependencyBuildItem("dev.langchain4j", "langchain4j-hibernate"));
    }

    /**
     * Declares one Hibernate ORM persistence unit per dynamic embedding store through
     * {@link AdditionalPersistenceUnitBuildItem}. Hibernate ORM then takes care of requesting the datasource,
     * resolving the dialect and recording the persistence unit.
     * <p>
     * This step must not depend on {@code JdbcDataSourceBuildItem}: datasources are defined after persistence units
     * are requested, so consuming datasource items here would form a build cycle. The database kind is resolved
     * through {@link DataSourceDbKindResolverBuildItem} instead, which only relies on build-time configuration and
     * the available JDBC driver extensions.
     */
    @BuildStep
    void produceDynamicPersistenceUnits(
            HibernateGenericBuildTimeConfig buildTimeConfig,
            Capabilities capabilities,
            DataSourcesBuildTimeConfig dataSourcesBuildTimeConfig,
            DataSourceDbKindResolverBuildItem dbKindResolver,
            List<PersistenceXmlDescriptorBuildItem> persistenceXmlDescriptors,
            List<HibernateEmbeddingStoreDatabaseKindMappingBuildItem> databaseKindMappings,
            BuildProducer<AdditionalPersistenceUnitBuildItem> additionalPersistenceUnits,
            BuildProducer<HibernateEmbeddingStoreMappingBuildItem> mappings,
            BuildProducer<ServiceProviderBuildItem> serviceProviders,
            BuildProducer<GeneratedResourceBuildItem> generatedResources,
            BuildProducer<ReflectiveMethodBuildItem> reflectiveMethods) {
        boolean anyDynamicStore = false;
        if (buildTimeConfig.defaultConfig().defaultStoreEnabled()) {
            anyDynamicStore |= produceDynamicPersistenceUnit(null, buildTimeConfig.defaultConfig(), capabilities,
                    dataSourcesBuildTimeConfig, dbKindResolver, persistenceXmlDescriptors, databaseKindMappings,
                    additionalPersistenceUnits, mappings, generatedResources, reflectiveMethods);
        }
        for (Map.Entry<String, HibernateGenericEmbeddingStoreBuildTimeConfig> entry : buildTimeConfig.namedConfig()
                .entrySet()) {
            anyDynamicStore |= produceDynamicPersistenceUnit(entry.getKey(), entry.getValue(), capabilities,
                    dataSourcesBuildTimeConfig, dbKindResolver, persistenceXmlDescriptors, databaseKindMappings,
                    additionalPersistenceUnits, mappings, generatedResources, reflectiveMethods);
        }
        if (anyDynamicStore) {
            serviceProviders.produce(new ServiceProviderBuildItem(AdditionalMappingContributor.class.getName(),
                    DynamicEmbeddingStoreAdditionalMappingContributor.class.getName()));
        }
    }

    private boolean produceDynamicPersistenceUnit(
            String storeName,
            HibernateGenericEmbeddingStoreBuildTimeConfig storeConfig,
            Capabilities capabilities,
            DataSourcesBuildTimeConfig dataSourcesBuildTimeConfig,
            DataSourceDbKindResolverBuildItem dbKindResolver,
            List<PersistenceXmlDescriptorBuildItem> persistenceXmlDescriptors,
            List<HibernateEmbeddingStoreDatabaseKindMappingBuildItem> databaseKindMappings,
            BuildProducer<AdditionalPersistenceUnitBuildItem> additionalPersistenceUnits,
            BuildProducer<HibernateEmbeddingStoreMappingBuildItem> mappings,
            BuildProducer<GeneratedResourceBuildItem> generatedResources,
            BuildProducer<ReflectiveMethodBuildItem> reflectiveMethods) {
        if (!shouldCreateDynamicPersistenceUnit(storeConfig, capabilities, dataSourcesBuildTimeConfig,
                persistenceXmlDescriptors)) {
            mappings.produce(new HibernateEmbeddingStoreMappingBuildItem(storeName, null, null, null, null, null));
            return false;
        }
        if (!persistenceXmlDescriptors.isEmpty()) {
            // Hibernate ORM ignores additional persistence units when a persistence.xml is used
            throw new ConfigurationException(
                    "The LangChain4j Hibernate dynamic embedding store configured through '"
                            + configPrefix(storeName)
                            + ".*' cannot be used together with a META-INF/persistence.xml file."
                            + " Either remove the persistence.xml file or map the embedding entity in it.");
        }

        String dataSourceName = storeConfig.datasource().orElse(DataSourceUtil.DEFAULT_DATASOURCE_NAME);
        Optional<String> dbKind = dbKindResolver.get().getOptional(dataSourceName);
        if (dbKind.isEmpty()) {
            throw new ConfigurationException(
                    "Unable to determine the database kind of datasource '" + dataSourceName
                            + "' used by the LangChain4j Hibernate dynamic embedding store configured through '"
                            + configPrefix(storeName) + ".*': "
                            + Reason.format(List.of(dbKindResolver.get().unavailableReason(dataSourceName,
                                    ProgrammingParadigm.BLOCKING))),
                    Set.of(DataSourceUtil.dataSourcePropertyKey(dataSourceName, "db-kind")));
        }
        Integer dimension = storeConfig.dimension().orElse(null);
        if (dimension == null) {
            throw new ConfigurationException(
                    "The config property " + configPrefix(storeName)
                            + ".dimension is required but it could not be found in any config source",
                    Set.of(configPrefix(storeName) + ".dimension"));
        }
        DatabaseKind databaseKind = resolveDatabaseKindMapping(databaseKindMappings, dbKind.get()).getDatabaseKind();
        String puName = dynamicPersistenceUnitName(storeName);
        String resourceSuffix = storeName == null ? "" : "-" + storeName;
        String createScript = "META-INF/langchain4j-hibernate-dynamic-create-script" + resourceSuffix + ".sql";
        String loadScript = "META-INF/langchain4j-hibernate-dynamic-load-script" + resourceSuffix + ".sql";

        AdditionalPersistenceUnitBuildItem.Builder persistenceUnit = AdditionalPersistenceUnitBuildItem
                .builder(puName, new Reason("LangChain4j Hibernate dynamic embedding store configured through '"
                        + configPrefix(storeName) + ".*'"))
                .dataSourceName(dataSourceName)
                .mappingFile(MAPPINGS_FILE)
                .property(SchemaToolingSettings.JAKARTA_HBM2DDL_DATABASE_ACTION + ".orm",
                        externalName(schemaManagementAction(storeConfig.schemaManagement().strategy())))
                .property(DynamicEmbeddingStoreAdditionalMappingContributor.TABLE_CONFIGURATION, storeConfig.table())
                .property(DynamicEmbeddingStoreAdditionalMappingContributor.DIMENSION_CONFIGURATION,
                        dimension.toString());

        String setupSql = databaseKind.getSetupSql();
        if (setupSql != null) {
            persistenceUnit
                    .property(SchemaToolingSettings.JAKARTA_HBM2DDL_CREATE_SOURCE, "script-then-metadata")
                    .property(SchemaToolingSettings.JAKARTA_HBM2DDL_CREATE_SCRIPT_SOURCE, createScript);
            generatedResources.produce(new GeneratedResourceBuildItem(createScript,
                    setupSql.getBytes(StandardCharsets.UTF_8)));
        }
        String importSql = storeConfig.createIndex()
                ? databaseKind.createIndexDDL(storeConfig.distanceFunction(), storeConfig.indexType().orElse(null),
                        storeConfig.table(), "embedding", storeConfig.indexOptions().orElse(null))
                : null;
        // Always set the load script, so that the default import.sql does not creep in
        persistenceUnit.property(SchemaToolingSettings.JAKARTA_HBM2DDL_LOAD_SCRIPT_SOURCE, loadScript);
        generatedResources.produce(new GeneratedResourceBuildItem(loadScript,
                (importSql == null ? "" : importSql).getBytes(StandardCharsets.UTF_8)));
        additionalPersistenceUnits.produce(persistenceUnit.build());

        if (io.quarkus.datasource.common.runtime.DatabaseKind.isPostgreSQL(dbKind.get())) {
            // Workaround for https://hibernate.atlassian.net/browse/HHH-19063
            reflectiveMethods.produce(new ReflectiveMethodBuildItem(
                    "Accessed in org.hibernate.engine.jdbc.env.internal.DefaultSchemaNameResolver.determineAppropriateResolverDelegate",
                    "org.postgresql.jdbc.PgConnection", "getSchema"));
        }

        Map<String, Object> queryHints = new HashMap<>();
        if (storeConfig.consistencyLevel().isPresent()) {
            queryHints.put(HibernateHints.HINT_QUERY_DATABASE,
                    List.of("consistencyLevel=" + storeConfig.consistencyLevel().get()));
        }
        mappings.produce(new HibernateEmbeddingStoreMappingBuildItem(
                storeName,
                dbKind.get(),
                puName,
                EMBEDDING_ENTITY.toString(),
                storeConfig.distanceFunction(),
                queryHints));
        return true;
    }

    private boolean shouldCreateDynamicPersistenceUnit(
            HibernateGenericEmbeddingStoreBuildTimeConfig dynamicBuildTimeConfig,
            Capabilities capabilities, DataSourcesBuildTimeConfig dataSourcesBuildTimeConfig,
            List<PersistenceXmlDescriptorBuildItem> persistenceXmlDescriptors) {
        // Same rule Hibernate ORM used for its implied blocking persistence unit before the request model:
        // no blocking unit is implied when only Hibernate Reactive is present without any JDBC datasource
        boolean anyJdbcDataSource = false;
        for (DataSourceBuildTimeConfig dataSource : dataSourcesBuildTimeConfig.dataSources().values()) {
            if (dataSource.dbKind().isPresent()) {
                anyJdbcDataSource = true;
                break;
            }
        }
        boolean impliedBlockingPersistenceUnit = !(capabilities.isPresent(Capability.HIBERNATE_REACTIVE)
                && !anyJdbcDataSource);
        return !impliedBlockingPersistenceUnit && persistenceXmlDescriptors.isEmpty()
                || !isEmpty(dynamicBuildTimeConfig);
    }

    private static String dynamicPersistenceUnitName(String storeName) {
        // Prefixed so that a named store never collides with an application persistence unit of the same name
        return storeName == null ? DEFAULT_DYNAMIC_PU_NAME : "<langchain4j-hibernate-dynamic-" + storeName + ">";
    }

    private static String configPrefix(String storeName) {
        return storeName == null ? "quarkus.langchain4j.generic" : "quarkus.langchain4j.generic." + storeName;
    }

    private static Action schemaManagementAction(
            HibernateGenericEmbeddingStoreBuildTimeConfig.HibernateGenerationStrategy strategy) {
        return switch (strategy) {
            case DROP -> Action.DROP;
            case DROP_AND_CREATE -> Action.CREATE;
            case CREATE -> Action.CREATE_ONLY;
            case NONE -> Action.POPULATE;
            case UPDATE -> Action.UPDATE;
            case VALIDATE -> Action.VALIDATE;
        };
    }

    private static String externalName(Action action) {
        // Prefer the JPA name: "create" means something else for the JPA and the hbm2ddl parsers
        return action.getExternalJpaName() != null ? action.getExternalJpaName() : action.getExternalHbm2ddlName();
    }

    private boolean isEmpty(HibernateGenericEmbeddingStoreBuildTimeConfig config) {
        return config.datasource().isEmpty()
                && config.dimension().isEmpty();
    }

    @BuildStep
    @Record(ExecutionTime.RUNTIME_INIT)
    void produceDatabaseKindMappings(
            HibernateEmbeddingStoreRecorder recorder,
            BuildProducer<HibernateEmbeddingStoreDatabaseKindMappingBuildItem> databaseKindMappingProducer) {
        for (String databaseKindName : List.of("db2", "mariadb", "mssql", "mysql", "postgresql", "oracle")) {
            databaseKindMappingProducer.produce(new HibernateEmbeddingStoreDatabaseKindMappingBuildItem(
                    databaseKindName, HibernateEmbeddingStoreRecorder.resolveDatabaseKind(databaseKindName),
                    recorder.resolveDatabaseKindRuntimeValue(databaseKindName)));
        }
    }

    @BuildStep
    EmbeddingStoreBuildItem embeddingStoreBuildItem() {
        return new EmbeddingStoreBuildItem();
    }

    @BuildStep
    @Record(ExecutionTime.RUNTIME_INIT)
    public void createBean(
            BuildProducer<SyntheticBeanBuildItem> beanProducer,
            HibernateEmbeddingStoreRecorder recorder,
            List<PersistenceUnitDescriptorBuildItem> pus,
            List<HibernateEmbeddingStoreDatabaseKindMappingBuildItem> databaseKindMappings,
            List<HibernateEmbeddingStoreMappingBuildItem> mappings,
            JpaModelIndexBuildItem indexBuildItem,
            JpaModelPersistenceUnitMappingBuildItem persistenceUnitMappingBuildItem) {
        for (HibernateEmbeddingStoreMappingBuildItem mapping : mappings) {
            createBean(beanProducer, recorder, mapping, pus, databaseKindMappings, indexBuildItem,
                    persistenceUnitMappingBuildItem);
        }
    }

    private void createBean(
            BuildProducer<SyntheticBeanBuildItem> beanProducer,
            HibernateEmbeddingStoreRecorder recorder,
            HibernateEmbeddingStoreMappingBuildItem mappingBuildItem,
            List<PersistenceUnitDescriptorBuildItem> pus,
            List<HibernateEmbeddingStoreDatabaseKindMappingBuildItem> databaseKindMappings,
            JpaModelIndexBuildItem indexBuildItem,
            JpaModelPersistenceUnitMappingBuildItem persistenceUnitMappingBuildItem) {

        AnnotationInstance entityManagerFactoryQualifier;
        String persistenceUnitName = null;
        if (mappingBuildItem.getPersistenceUnitName().isPresent()) {
            persistenceUnitName = mappingBuildItem.getPersistenceUnitName().get();
            entityManagerFactoryQualifier = AnnotationInstance.builder(PersistenceUnit.class)
                    .add("value", persistenceUnitName)
                    .build();
        } else {
            List<ClassInfo> entityClassInfos = getEntityClassInfos(indexBuildItem);
            for (ClassInfo entityClassInfo : entityClassInfos) {
                Set<String> persistenceUnits = persistenceUnitMappingBuildItem.getEntityToPersistenceUnits()
                        .get(entityClassInfo.name().toString());
                if (persistenceUnits != null && !persistenceUnits.isEmpty()) {
                    if (persistenceUnits.size() == 1) {
                        String persistenceUnit = persistenceUnits.iterator().next();
                        if (persistenceUnitName != null && persistenceUnitName.equals(persistenceUnit)) {
                            throw new IllegalArgumentException(
                                    "Can't determine persistence unit for HibernateEmbeddingStore, because candidate classes are part of multiple persistence units: ["
                                            + persistenceUnitName + ", " + persistenceUnit + "]");
                        }
                        persistenceUnitName = persistenceUnit;
                    } else {
                        throw new IllegalArgumentException(
                                "Can't determine entity class for HibernateEmbeddingStore, because the candidate class "
                                        + entityClassInfo.name() + " is part of multiple persistence units: "
                                        + persistenceUnits);
                    }
                }
            }

            if (persistenceUnitName == null) {
                throw new IllegalArgumentException(
                        "Can't determine persistence unit for HibernateEmbeddingStore, because none of the candidate classes are part of a persistence unit: "
                                + entityClassInfos.stream().map(ClassInfo::name).toList());
            }
            entityManagerFactoryQualifier = "<default>".equals(persistenceUnitName)
                    ? AnnotationInstance.builder(Default.class).build()
                    : AnnotationInstance.builder(PersistenceUnit.class)
                            .add("value", persistenceUnitName)
                            .build();
        }

        PersistenceUnitDescriptorBuildItem persistenceUnitDescriptor = getPersistenceUnitDescriptor(pus, persistenceUnitName);
        String databaseKind = persistenceUnitDescriptor.getConfig().getDbKind().get();

        ClassInfo entityClassInfo;
        if (mappingBuildItem.getEntityName().isPresent()) {
            String entityName = mappingBuildItem.getEntityName().get();
            entityClassInfo = indexBuildItem.getIndex().getClassByName(entityName);
            if (entityClassInfo != null) {
                // If there is a top-level class with the given entity name as class name,
                // but has no @Entity annotation, ignore it, unless it's the dynamic embedding entity
                if (entityClassInfo.annotation(ENTITY) == null && !entityName.equals(EMBEDDING_ENTITY.toString())) {
                    entityClassInfo = null;
                }
            }
            if (entityClassInfo == null) {
                // Search for @Entity annotated classes
                for (AnnotationInstance annotation : indexBuildItem.getIndex().getAnnotations(ENTITY)) {
                    ClassInfo annotationTargetClass = annotation.target().asClass();
                    AnnotationValue nameValue = annotation.value("name");
                    String explicitEntityName = nameValue == null ? "" : nameValue.asString();
                    // Match explicit name or implicit via simple class name
                    if (entityName.equals(explicitEntityName)
                            || explicitEntityName.isEmpty() && annotationTargetClass.simpleName().equals(entityName)) {
                        entityClassInfo = annotationTargetClass;
                        break;
                    }
                }
            }
            if (entityClassInfo == null) {
                throw new IllegalArgumentException(
                        "Unable to find entity class for entity name configured for HibernateEmbeddingStore " + entityName);
            }
        } else {
            // Search for @Embedding annotations
            List<ClassInfo> entityClassInfos = getEntityClassInfos(indexBuildItem);
            // Ignore classes that are not part of the chosen PU
            String persistenceUnit = persistenceUnitName;
            entityClassInfos.removeIf(
                    classInfo -> !persistenceUnitMappingBuildItem.getEntityToPersistenceUnits().get(classInfo.name().toString())
                            .contains(persistenceUnit));
            entityClassInfo = switch (entityClassInfos.size()) {
                case 0 -> throw new IllegalArgumentException(
                        "Unable to find entity classes containing @Embedding annotation for configured HibernateEmbeddingStore");
                case 1 -> entityClassInfos.get(0);
                default -> throw new IllegalArgumentException(
                        "Multiple entity classes containing @Embedding annotation found. Please explicitly configure quarkus.langchain4j.hibernate-orm"
                                + (mappingBuildItem.getEmbeddingStoreName() == null ? ""
                                        : ("." + mappingBuildItem.getEmbeddingStoreName()))
                                + ".entity-name");
            };
        }

        String entityName = entityClassInfo.name().toString();
        String embeddingAttributeName = null;
        String embeddedTextAttributeName = null;
        String unmappedMetadataAttributeName = null;
        DistanceFunction localDistanceFunction = null;
        List<String> metadataAttributeNameList = new ArrayList<>();

        for (AnnotationTarget annotationTarget : getFieldsAndMethods(entityClassInfo, indexBuildItem)) {
            String attributeName;
            if (annotationTarget instanceof FieldInfo fieldInfo) {
                attributeName = fieldInfo.name();
            } else if (annotationTarget instanceof MethodInfo methodInfo) {
                attributeName = attributeName(methodInfo);
            } else {
                attributeName = null;
            }
            if (attributeName != null) {
                AnnotationInstance embeddingVectorAnnotation = annotationTarget.annotation(EMBEDDING_VECTOR);
                if (embeddingVectorAnnotation != null) {
                    if (embeddingAttributeName != null) {
                        throw new IllegalArgumentException("Multiple @Embedding/@EmbeddingVector annotated attributes ["
                                + embeddingAttributeName + "," + attributeName
                                + "] found on " + entityName
                                + ". Make sure to specify only a single embedding attribute");
                    }
                    embeddingAttributeName = attributeName;
                    AnnotationValue distance = embeddingVectorAnnotation.value("distance");
                    localDistanceFunction = distance == null ? null : DistanceFunction.valueOf(distance.asEnum());
                }
                if (annotationTarget.hasAnnotation(EMBEDDING)) {
                    if (embeddingAttributeName != null) {
                        throw new IllegalArgumentException("Multiple @Embedding/@EmbeddingVector annotated attributes ["
                                + embeddingAttributeName + "," + attributeName
                                + "] found on " + entityName
                                + ". Make sure to specify only a single embedding attribute");
                    }
                    embeddingAttributeName = attributeName;
                }
                if (annotationTarget.hasAnnotation(EMBEDDED_TEXT)) {
                    if (embeddedTextAttributeName != null) {
                        throw new IllegalArgumentException("Multiple @EmbeddedText annotated attributes ["
                                + embeddedTextAttributeName + "," + attributeName
                                + "] found on " + entityName
                                + ". Make sure to specify only a single embedded text attribute");
                    }
                    embeddedTextAttributeName = attributeName;
                }
                if (annotationTarget.hasAnnotation(UNMAPPED_METADATA)) {
                    if (unmappedMetadataAttributeName != null) {
                        throw new IllegalArgumentException("Multiple @UnmappedMetadata annotated attributes ["
                                + unmappedMetadataAttributeName + "," + attributeName
                                + "] found on " + entityName
                                + ". Make sure to specify only a single unmapped metadata attribute");
                    }
                    unmappedMetadataAttributeName = attributeName;
                }
                if (annotationTarget.hasAnnotation(METADATA_ATTRIBUTE)) {
                    metadataAttributeNameList.add(attributeName);
                }
            }
        }
        if (embeddingAttributeName == null) {
            throw new IllegalArgumentException("Embedding attribute not found on " + entityName
                    + ". Did you forget to annotate @Embedding on an attribute?");
        }
        if (unmappedMetadataAttributeName == null) {
            throw new IllegalArgumentException("Text metadata attribute not found on " + entityName
                    + ". Did you forget to annotate @UnmappedMetadata on an attribute?");
        }
        String[] metadataAttributeNames = metadataAttributeNameList.toArray(new String[0]);

        final DistanceFunction distanceFunction = mappingBuildItem.getDistanceFunction() != null
                ? mappingBuildItem.getDistanceFunction()
                : localDistanceFunction != null
                        ? localDistanceFunction
                        : DistanceFunction.COSINE;

        final AnnotationInstance[] qualifiers;
        if (mappingBuildItem.getEmbeddingStoreName() == null) {
            qualifiers = new AnnotationInstance[0];
        } else {
            qualifiers = new AnnotationInstance[] {
                    AnnotationInstance.builder(EmbeddingStoreName.class)
                            .add("value", mappingBuildItem.getEmbeddingStoreName())
                            .build()
            };
        }
        HibernateEmbeddingStoreDatabaseKindMappingBuildItem databaseKindMapping;
        if (mappingBuildItem.getDatabaseKind() == null) {
            databaseKindMapping = resolveDatabaseKindMapping(databaseKindMappings, databaseKind);
        } else {
            databaseKindMapping = resolveDatabaseKindMapping(databaseKindMappings, mappingBuildItem.getDatabaseKind());
            HibernateEmbeddingStoreDatabaseKindMappingBuildItem persistenceUnitMapping = resolveDatabaseKindMapping(
                    databaseKindMappings, databaseKind);
            if (databaseKindMapping.getDatabaseKind() != persistenceUnitMapping.getDatabaseKind()) {
                throw new IllegalArgumentException("Database kind on persistence unit [" + databaseKind
                        + "] is incompatible with database kind of JDBC datasource [" + mappingBuildItem.getDatabaseKind()
                        + "]");
            }
        }

        beanProducer.produce(SyntheticBeanBuildItem
                .configure(HIBERNATE_EMBEDDING_STORE)
                .types(ClassType.create(HibernateEmbeddingStore.class),
                        ParameterizedType.create(HibernateEmbeddingStore.class, ClassType.create(entityClassInfo.name())),
                        ClassType.create(EmbeddingStore.class),
                        ParameterizedType.create(EmbeddingStore.class, ClassType.create(TextSegment.class)))
                .setRuntimeInit()
                .defaultBean()
                .unremovable()
                .scope(ApplicationScoped.class)
                .createWith(recorder.embeddingStoreFunction(
                        databaseKindMapping.getDatabaseKindRuntimeValue(),
                        entityName,
                        embeddingAttributeName,
                        embeddedTextAttributeName,
                        unmappedMetadataAttributeName,
                        metadataAttributeNames,
                        "<default>".equals(persistenceUnitName) ? null : persistenceUnitName,
                        distanceFunction,
                        mappingBuildItem.getQueryHints()))
                .addInjectionPoint(ClassType.create(DotName.createSimple(EntityManagerFactory.class)),
                        entityManagerFactoryQualifier)
                .qualifiers(qualifiers)
                .done());

        DatabaseKind langchain4jDatabaseKind = databaseKindMapping.getDatabaseKind();
        // EmbeddingStores for a persistence unit (when databaseKind is null) should run the setup SQL for convenience
        if (mappingBuildItem.getDatabaseKind() == null
                && langchain4jDatabaseKind != null && langchain4jDatabaseKind.getSetupSql() != null) {
            AnnotationInstance datasourceQualifier = persistenceUnitDescriptor.getConfig().getDataSource()
                    .filter(dn -> !"<default>".equals(dn))
                    .map(dn -> AnnotationInstance.builder(DataSource.class).add("value", dn).build())
                    .orElse(AnnotationInstance.builder(Default.class).build());

            beanProducer.produce(SyntheticBeanBuildItem
                    .configure(SETUP_VECTOR_CONFIG_AGROAL_POOL_INTERCEPTOR)
                    .types(ClassType.create(AGROAL_POOL_INTERCEPTOR))
                    .setRuntimeInit()
                    .unremovable()
                    .scope(ApplicationScoped.class)
                    .supplier(recorder.setupVectorConfigAgroalPoolInterceptor(langchain4jDatabaseKind.getSetupSql()))
                    .qualifiers(datasourceQualifier)
                    .done());
        }
    }

    private HibernateEmbeddingStoreDatabaseKindMappingBuildItem resolveDatabaseKindMapping(
            List<HibernateEmbeddingStoreDatabaseKindMappingBuildItem> databaseKindMappings,
            String databaseKind) {
        for (HibernateEmbeddingStoreDatabaseKindMappingBuildItem databaseKindMapping : databaseKindMappings) {
            if (databaseKind.equals(databaseKindMapping.getDatabaseKindName())) {
                return databaseKindMapping;
            }
        }

        throw new IllegalArgumentException(
                "Unsupported database kind for Langchain4j Hibernate EmbeddingStore: " + databaseKind
                        + ". Available kinds are: " + databaseKindMappings);
    }

    private static List<ClassInfo> getEntityClassInfos(JpaModelIndexBuildItem indexBuildItem) {
        List<ClassInfo> entityClassInfos = new ArrayList<>();
        List<AnnotationInstance> annotations = concat(
                indexBuildItem.getIndex().getAnnotations(EMBEDDING),
                indexBuildItem.getIndex().getAnnotations(EMBEDDING_VECTOR));
        for (AnnotationInstance annotation : annotations) {
            AnnotationTarget target = annotation.target();
            ClassInfo potentialEntityClass;
            if (target instanceof MethodInfo methodInfo) {
                potentialEntityClass = methodInfo.declaringClass();
            } else if (target instanceof FieldInfo fieldInfo) {
                potentialEntityClass = fieldInfo.declaringClass();
            } else {
                // Ignore other annotation targets
                potentialEntityClass = null;
            }
            if (potentialEntityClass != null && potentialEntityClass.annotation(ENTITY) != null) {
                entityClassInfos.add(potentialEntityClass);
            }
        }
        return entityClassInfos;
    }

    private static <T> List<T> concat(List<T> list1, List<T> list2) {
        if (list1 == null || list1.isEmpty()) {
            return list2;
        }
        if (list2 == null || list2.isEmpty()) {
            return list1;
        }
        ArrayList<T> list = new ArrayList<>(list1.size() + list2.size());
        list.addAll(list1);
        list.addAll(list2);
        return list;
    }

    private String attributeName(MethodInfo methodInfo) {
        if (methodInfo.parametersCount() == 0 && methodInfo.returnType() != ClassType.VOID_CLASS) {
            String methodName = methodInfo.name();
            if (methodName.startsWith("get") && methodName.length() > 3 && Character.isUpperCase(methodName.charAt(3))) {
                return Character.toLowerCase(methodName.charAt(3)) + methodName.substring(4);
            } else if (methodName.startsWith("is") && methodName.length() > 2 && Character.isUpperCase(methodName.charAt(2))) {
                return Character.toLowerCase(methodName.charAt(2)) + methodName.substring(3);
            } else {
                return methodName;
            }
        } else {
            return null;
        }
    }

    private List<AnnotationTarget> getFieldsAndMethods(ClassInfo entityClassInfo, JpaModelIndexBuildItem indexBuildItem) {
        ArrayList<AnnotationTarget> annotationTargets = new ArrayList<>();
        do {
            annotationTargets.addAll(entityClassInfo.fields());
            annotationTargets.addAll(entityClassInfo.methods());
            entityClassInfo = indexBuildItem.getIndex().getClassByName(entityClassInfo.superName());
        } while (entityClassInfo != null && !DotNames.OBJECT.equals(entityClassInfo.name()));
        return annotationTargets;
    }

    private PersistenceUnitDescriptorBuildItem getPersistenceUnitDescriptor(
            List<PersistenceUnitDescriptorBuildItem> pus,
            String persistenceUnitName) {
        for (PersistenceUnitDescriptorBuildItem pu : pus) {
            if (persistenceUnitName.equals(pu.getPersistenceUnitName())) {
                return pu;
            }
        }
        throw new IllegalArgumentException("No persistence unit found for name " + persistenceUnitName);
    }
}
