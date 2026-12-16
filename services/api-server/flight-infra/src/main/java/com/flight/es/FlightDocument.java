package com.flight.es;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.elasticsearch.annotations.Document;
import org.springframework.data.elasticsearch.annotations.Field;
import org.springframework.data.elasticsearch.annotations.FieldType;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Document(indexName = "flights")
public class FlightDocument {
    @Id
    private Long id;
    private String flightNo;
    private Long airlineId;
    private String airlineCode;
    private String airlineName;
    private String departureAirportCode;
    @Field(type = FieldType.Text, analyzer = "standard", searchAnalyzer = "standard")
    private String departureAirportName;
    @Field(type = FieldType.Text, analyzer = "standard", searchAnalyzer = "standard")
    private String departureCity;
    private String arrivalAirportCode;
    @Field(type = FieldType.Text, analyzer = "standard", searchAnalyzer = "standard")
    private String arrivalAirportName;
    @Field(type = FieldType.Text, analyzer = "standard", searchAnalyzer = "standard")
    private String arrivalCity;
    // 时间字段以 epoch 毫秒（long）存储，与 ES 索引中的 `long` 映射一致；
    // 使用 Long 而非 LocalDateTime，避免 Spring Data ES 在读写及范围查询时
    // 对日期类型做转换而抛出异常（导致搜索失败回退 DB）。
    private Long departureTime;
    private Long arrivalTime;
    private Integer durationMinutes;
    private String status;
    private String aircraftType;
    private Boolean isDirect;
    private Integer luggageAllowance;
    @Field(type = FieldType.Text, analyzer = "standard", searchAnalyzer = "standard")
    private String route;  // "北京→上海" 用于全文搜索
}
