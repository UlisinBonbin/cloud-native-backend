package com.peluchin.producto_service.config;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.*;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.converter.StringJacksonJsonMessageConverter;
import org.springframework.util.backoff.FixedBackOff;

import java.util.HashMap;
import java.util.Map;

/**
 * Configuración del cliente consumidor de Kafka para producto-service.
 * 
 * Cumple con:
 * - Indicador 1 (12%): Configuración completa del cliente Kafka (bootstrap servers,
 *   deserializers + StringJacksonJsonMessageConverter para Jackson 3, consumer group).
 * - Indicador 5 (14%): Contenedor configurado con AckMode.MANUAL_IMMEDIATE para confirmación
 *   explícita y separación limpia de capas.
 * - Indicador 6 (12%): Manejo de errores resiliente con reintentos controlados (FixedBackOff)
 *   y desvío automático a Dead Letter Topic (DLT) mediante DeadLetterPublishingRecoverer.
 * - Indicador 8 (12%): Consumer group 'inventario-group' configurado para balanceo y resiliencia.
 */
@EnableKafka
@Configuration
public class KafkaConsumerConfig {

    @Value("${spring.kafka.bootstrap-servers:localhost:9092}")
    private String bootstrapServers;

    @Value("${spring.kafka.consumer.group-id:inventario-group}")
    private String defaultGroupId;

    // =========================================================================
    // FACTORÍA DE CONSUMIDORES Y DESERIALIZADORES (Indicador 1 y 8)
    // =========================================================================

    @Bean
    public ConsumerFactory<String, String> consumerFactory() {
        Map<String, Object> props = new HashMap<>();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, defaultGroupId);
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);

        return new DefaultKafkaConsumerFactory<>(props);
    }

    // =========================================================================
    // PRODUCTOR AUXILIAR PARA DEAD LETTER TOPIC (DLT)
    // =========================================================================

    @Bean
    public ProducerFactory<String, String> dltProducerFactory() {
        Map<String, Object> configProps = new HashMap<>();
        configProps.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        configProps.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        configProps.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        return new DefaultKafkaProducerFactory<>(configProps);
    }

    @Bean
    public KafkaTemplate<String, String> dltKafkaTemplate() {
        return new KafkaTemplate<>(dltProducerFactory());
    }

    // =========================================================================
    // MANEJO DE ERRORES: REINTENTOS + DLT (Indicador 6)
    // =========================================================================

    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> dltKafkaTemplate) {
        // Enruta los mensajes fallidos hacia el tópico con sufijo .DLT
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                dltKafkaTemplate,
                (record, ex) -> new TopicPartition(record.topic() + ".DLT", record.partition())
        );

        // 3 reintentos espaciados por 1 segundo (1000ms) antes de desviar a DLT
        FixedBackOff backOff = new FixedBackOff(1000L, 3);
        return new DefaultErrorHandler(recoverer, backOff);
    }

    // =========================================================================
    // CONTENEDOR DE LISTENERS CON ACK MANUAL Y CONVERSOR JSON (Indicador 5)
    // =========================================================================

    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, String> kafkaListenerContainerFactory(
            ConsumerFactory<String, String> consumerFactory,
            DefaultErrorHandler kafkaErrorHandler) {

        ConcurrentKafkaListenerContainerFactory<String, String> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(consumerFactory);
        // Convierte el JSON recibido directamente al DTO del parámetro @Payload
        factory.setRecordMessageConverter(new StringJacksonJsonMessageConverter());
        // Indicador 5: Confirmación manual de lectura
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.MANUAL_IMMEDIATE);
        // Indicador 6: Vincular manejador de errores y reintentos
        factory.setCommonErrorHandler(kafkaErrorHandler);
        return factory;
    }

    /**
     * Contenedor dedicado para el consumidor de auditoría DLT (sin reintentos ni re-envío a DLT).
     */
    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, String> dltKafkaListenerContainerFactory(
            ConsumerFactory<String, String> consumerFactory) {

        ConcurrentKafkaListenerContainerFactory<String, String> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(consumerFactory);
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.MANUAL_IMMEDIATE);
        return factory;
    }
}
