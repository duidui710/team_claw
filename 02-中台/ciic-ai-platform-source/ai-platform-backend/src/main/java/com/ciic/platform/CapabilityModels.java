package com.ciic.platform;

import java.util.*;
import tools.jackson.databind.json.JsonMapper;

/** Business contracts independent of Ingress, WasmPlugin and native route DTOs. */
public final class CapabilityModels {
    public enum Type { MODEL, HTTP, OCR, WORKFLOW, MCP }
    public enum Visibility { PRIVATE, PLATFORM, ORGANIZATIONS }
    public enum AuthMode { GATEWAY_ONLY, PASS_THROUGH, FIXED_UPSTREAM_CREDENTIAL }
    public enum TagSource { HEADER, QUERY }
    public enum TagOperator { EQUAL, NOT_EQUAL, PREFIX, IN, NOT_IN }
    public enum TagLogic { AND, OR }
    public record TagCondition(TagSource source,String key,TagOperator operator,List<String> values) {}
    public record TagRule(String tag,TagLogic logic,List<TagCondition> conditions) {}
    public record TagWeight(String tag,Integer weight) {}
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record TrafficTag(String defaultTag,List<TagRule> rules,List<TagWeight> weights) {}
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record ErrorResponse(List<Integer> statuses,Map<String,Object> body,Integer maxResponseBytes,@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) List<GatewayError> gatewayErrors) { public ErrorResponse(List<Integer> statuses,Map<String,Object> body,Integer maxResponseBytes){this(statuses,body,maxResponseBytes,null);} }
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record LocalRateLimit(Integer requestsPerSecond,Integer requestsPerMinute) {}
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record MaskingRule(String pattern,String replacement) {}
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record DataMasking(List<MaskingRule> replacements,List<String> denyWords,Integer maxBodyBytes) { public DataMasking(List<MaskingRule> replacements,List<String> denyWords){this(replacements,denyWords,null);} }
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record RewriteVariable(TransformTarget target,String name,Integer captureGroup) {}
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record RewriteRule(String pattern,String replacement,String queryAppend,String queryTemplate,List<RewriteVariable> variables,Boolean continueMatching) {}
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record PathRewrite(List<RewriteRule> rules) {}
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record GatewayError(Integer status,String matchBody,Map<String,Object> body) {}
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record StaticResponse(Integer status,Map<String,Object> body,Integer maxRequestBytes) {}
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record McpMetadata(List<String> methods,Integer maxHeaderBytes) {
        public McpMetadata {if(methods!=null)methods=Collections.unmodifiableList(new ArrayList<>(methods));}
    }
    public enum TransformOperation { REMOVE, RENAME, REPLACE, ADD }
    public enum TransformTarget { HEADER, QUERY, BODY }
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record TransformRule(TransformOperation operation,TransformTarget target,String key,String newKey,Object value) {}
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record MessageTransform(List<TransformRule> requestRules,List<TransformRule> responseRules,Integer maxBodyBytes) {
        public MessageTransform { if(requestRules!=null)requestRules=Collections.unmodifiableList(new ArrayList<>(requestRules));if(responseRules!=null)responseRules=Collections.unmodifiableList(new ArrayList<>(responseRules)); }
    }
    public record RestMcpArgument(String name,String type,String description,Boolean required) {}
    public record RestMcpTool(String name,String description,String path,List<RestMcpArgument> arguments,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String upstreamId) {
        public RestMcpTool(String name,String description,String path,List<RestMcpArgument> arguments){this(name,description,path,arguments,null);}
        public RestMcpTool {if(arguments!=null)arguments=Collections.unmodifiableList(new ArrayList<>(arguments));}
    }
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record RestMcp(String toolName,String description,List<RestMcpArgument> arguments,List<RestMcpTool> tools) {
        public RestMcp(String toolName,String description,List<RestMcpArgument> arguments){this(toolName,description,arguments,null);}
        public RestMcp {
            if(arguments!=null)arguments=Collections.unmodifiableList(new ArrayList<>(arguments));
            if(tools!=null)tools=Collections.unmodifiableList(new ArrayList<>(tools));
        }
    }
    public record UpstreamInput(String name,String host,Integer port,String scheme,AuthMode authMode,String credential) {}
    public record Probe(String method,String body,Integer expectedStatus,Boolean readOnly) {}
    public record NativeModelTarget(String model,Integer weight) {}
    public record AiDeployment(String deploymentId,String upstreamId,String upstreamPath,String upstreamModel,Integer weight) {}
    public record AiSessionAffinity(Boolean enabled) {}
    public record ResponseCache(Integer ttlSeconds) {}
    public record TokenQuota(Boolean enabled) {}
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record IpAccess(List<String> allowCidrs,List<String> denyCidrs,
        String sourceType,String headerName,Integer statusCode,String message) {
        public IpAccess(List<String> allowCidrs,List<String> denyCidrs){this(allowCidrs,denyCidrs,null,null,null,null);}
    }
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record RequestBlocking(List<String> urlContains,List<String> urlEquals,List<String> headerContains,
        Boolean caseSensitive,List<String> bodyContains,Integer statusCode) {
        public RequestBlocking(List<String> urlContains,List<String> urlEquals,List<String> headerContains,Boolean caseSensitive){
            this(urlContains,urlEquals,headerContains,caseSensitive,null,null);
        }
    }
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record RequestValidation(Map<String,Object> bodySchema,Map<String,Object> headerSchema,Integer maxRequestBytes) { public RequestValidation(Map<String,Object> bodySchema,Map<String,Object> headerSchema){this(bodySchema,headerSchema,null);} }
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record TrafficLimits(Integer requestsPerMinute,Integer requestsPerDay,Integer tokensPerMinute,Integer tokensPerDay,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Map<String,TrafficLimits> applicationOverrides) {
        public TrafficLimits(Integer requestsPerMinute,Integer requestsPerDay,Integer tokensPerMinute,Integer tokensPerDay){this(requestsPerMinute,requestsPerDay,tokensPerMinute,tokensPerDay,null);}
        public TrafficLimits {if(applicationOverrides!=null)applicationOverrides=Collections.unmodifiableMap(new LinkedHashMap<>(applicationOverrides));}
    }
    public record Cors(List<String> allowedOrigins,List<String> allowedMethods,List<String> allowedHeaders,List<String> exposedHeaders,
        Boolean allowCredentials,Integer maxAgeSeconds,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) List<String> allowedOriginPatterns) {
        public Cors(List<String> allowedOrigins,List<String> allowedMethods,List<String> allowedHeaders,List<String> exposedHeaders,Boolean allowCredentials,Integer maxAgeSeconds){
            this(allowedOrigins,allowedMethods,allowedHeaders,exposedHeaders,allowCredentials,maxAgeSeconds,null);
        }
        public Cors { if(allowedOrigins!=null)allowedOrigins=List.copyOf(allowedOrigins);if(allowedMethods!=null)allowedMethods=List.copyOf(allowedMethods);if(allowedHeaders!=null)allowedHeaders=List.copyOf(allowedHeaders);if(exposedHeaders!=null)exposedHeaders=List.copyOf(exposedHeaders);if(allowedOriginPatterns!=null)allowedOriginPatterns=List.copyOf(allowedOriginPatterns); }
    }
    public record AiLoadBalancing(String strategy) {}
    public record AiRouting(String logicalModel,List<AiDeployment> deployments,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) AiSessionAffinity sessionAffinity,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) AiLoadBalancing loadBalancing,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String primaryDeploymentId) {
        public AiRouting(String logicalModel,List<AiDeployment> deployments){this(logicalModel,deployments,null,null,null);}
        public AiRouting(String logicalModel,List<AiDeployment> deployments,AiSessionAffinity sessionAffinity){this(logicalModel,deployments,sessionAffinity,null,null);}
        public AiRouting(String logicalModel,List<AiDeployment> deployments,AiSessionAffinity sessionAffinity,AiLoadBalancing loadBalancing){this(logicalModel,deployments,sessionAffinity,loadBalancing,null);}
        public AiRouting { if(deployments!=null)deployments=Collections.unmodifiableList(new ArrayList<>(deployments)); }
    }
    public record InterfaceInput(String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) AiRouting aiRouting,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Cors cors,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) TrafficLimits trafficLimits,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) ResponseCache responseCache,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) TokenQuota tokenQuota,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) RequestValidation requestValidation,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) IpAccess ipAccess,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) RequestBlocking requestBlocking,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) MessageTransform messageTransform,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) TrafficTag trafficTag,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) ErrorResponse errorResponse,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) StaticResponse staticResponse,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) McpMetadata mcpMetadata,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) RestMcp restMcp,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) LocalRateLimit localRateLimit,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) DataMasking dataMasking,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) PathRewrite pathRewrite,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) OperationScope operation,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) ChatThinking chatThinking,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String upstreamModel,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) List<NativeModelTarget> nativeModelTargets) {
        public InterfaceInput(String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,
        AiRouting aiRouting,
        Cors cors,
        TrafficLimits trafficLimits,
        ResponseCache responseCache,
        TokenQuota tokenQuota,
        RequestValidation requestValidation,
        IpAccess ipAccess,
        RequestBlocking requestBlocking,
        MessageTransform messageTransform,
        TrafficTag trafficTag,
        ErrorResponse errorResponse,
        StaticResponse staticResponse,
        McpMetadata mcpMetadata,
        RestMcp restMcp,
        LocalRateLimit localRateLimit,
        DataMasking dataMasking,
        PathRewrite pathRewrite,
        OperationScope operation,
        ChatThinking chatThinking,
        String upstreamModel) {
            this(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,mcpMetadata,restMcp,localRateLimit,dataMasking,pathRewrite,operation,chatThinking,upstreamModel,null);
        }
        public InterfaceInput(String key, String path, CapturePlans.Protocol protocol, String upstreamId, String upstreamPath, Probe probe, AiRouting aiRouting, Cors cors, TrafficLimits trafficLimits, ResponseCache responseCache, TokenQuota tokenQuota, RequestValidation requestValidation, IpAccess ipAccess, RequestBlocking requestBlocking, MessageTransform messageTransform, TrafficTag trafficTag, ErrorResponse errorResponse, StaticResponse staticResponse, McpMetadata mcpMetadata, RestMcp restMcp, LocalRateLimit localRateLimit, DataMasking dataMasking, PathRewrite pathRewrite, OperationScope operation, ChatThinking chatThinking) {
            this(key, path, protocol, upstreamId, upstreamPath, probe, aiRouting, cors, trafficLimits, responseCache, tokenQuota, requestValidation, ipAccess, requestBlocking, messageTransform, trafficTag, errorResponse, staticResponse, mcpMetadata, restMcp, localRateLimit, dataMasking, pathRewrite, operation, chatThinking, null);
        }
        public InterfaceInput(String key, String path, CapturePlans.Protocol protocol, String upstreamId, String upstreamPath, Probe probe, AiRouting aiRouting, Cors cors, TrafficLimits trafficLimits, ResponseCache responseCache, TokenQuota tokenQuota, RequestValidation requestValidation, IpAccess ipAccess, RequestBlocking requestBlocking, MessageTransform messageTransform, TrafficTag trafficTag, ErrorResponse errorResponse, StaticResponse staticResponse, McpMetadata mcpMetadata, RestMcp restMcp, LocalRateLimit localRateLimit, DataMasking dataMasking, PathRewrite pathRewrite, OperationScope operation) {
            this(key, path, protocol, upstreamId, upstreamPath, probe, aiRouting, cors, trafficLimits, responseCache, tokenQuota, requestValidation, ipAccess, requestBlocking, messageTransform, trafficTag, errorResponse, staticResponse, mcpMetadata, restMcp, localRateLimit, dataMasking, pathRewrite, operation, null);
        }
        public InterfaceInput(String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors,TrafficLimits trafficLimits,ResponseCache responseCache,TokenQuota tokenQuota,RequestValidation requestValidation,IpAccess ipAccess,RequestBlocking requestBlocking,MessageTransform messageTransform,TrafficTag trafficTag,ErrorResponse errorResponse,StaticResponse staticResponse,McpMetadata mcpMetadata,RestMcp restMcp,LocalRateLimit localRateLimit,DataMasking dataMasking,PathRewrite pathRewrite){this(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,mcpMetadata,restMcp,localRateLimit,dataMasking,pathRewrite,null);}
        public InterfaceInput withOperation(OperationScope scope){return new InterfaceInput(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,mcpMetadata,restMcp,localRateLimit,dataMasking,pathRewrite,scope,chatThinking,upstreamModel,nativeModelTargets);}
        public InterfaceInput(String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors,TrafficLimits trafficLimits,ResponseCache responseCache,TokenQuota tokenQuota,RequestValidation requestValidation,IpAccess ipAccess,RequestBlocking requestBlocking,MessageTransform messageTransform,TrafficTag trafficTag,ErrorResponse errorResponse,StaticResponse staticResponse,McpMetadata mcpMetadata,RestMcp restMcp){this(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,mcpMetadata,restMcp,null,null,null);}
        public InterfaceInput withLocalRateLimit(LocalRateLimit value){return new InterfaceInput(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,mcpMetadata,restMcp,value,dataMasking,pathRewrite,operation,chatThinking,upstreamModel,nativeModelTargets);}
        public InterfaceInput withDataMasking(DataMasking value){return new InterfaceInput(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,mcpMetadata,restMcp,localRateLimit,value,pathRewrite,operation,chatThinking,upstreamModel,nativeModelTargets);}
        public InterfaceInput withPathRewrite(PathRewrite value){return new InterfaceInput(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,mcpMetadata,restMcp,localRateLimit,dataMasking,value,operation,chatThinking,upstreamModel,nativeModelTargets);}

        public InterfaceInput withRestMcp(RestMcp value){return new InterfaceInput(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,mcpMetadata,value,localRateLimit,dataMasking,pathRewrite,operation,chatThinking,upstreamModel,nativeModelTargets);}
        public InterfaceInput(String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe, AiRouting aiRouting, Cors cors, TrafficLimits trafficLimits, ResponseCache responseCache, TokenQuota tokenQuota, RequestValidation requestValidation, IpAccess ipAccess, RequestBlocking requestBlocking, MessageTransform messageTransform, TrafficTag trafficTag, ErrorResponse errorResponse, StaticResponse staticResponse, McpMetadata mcpMetadata){this(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,mcpMetadata,null);}
        public InterfaceInput(String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors,TrafficLimits trafficLimits,ResponseCache responseCache,TokenQuota tokenQuota,RequestValidation requestValidation,IpAccess ipAccess,RequestBlocking requestBlocking,MessageTransform messageTransform,TrafficTag trafficTag,ErrorResponse errorResponse,StaticResponse staticResponse){this(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,null);}
        public InterfaceInput(String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors,TrafficLimits trafficLimits,ResponseCache responseCache,TokenQuota tokenQuota,RequestValidation requestValidation,IpAccess ipAccess,RequestBlocking requestBlocking,MessageTransform messageTransform,TrafficTag trafficTag,ErrorResponse errorResponse){this(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,null);}
        public InterfaceInput(String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors,TrafficLimits trafficLimits,ResponseCache responseCache,TokenQuota tokenQuota,RequestValidation requestValidation,IpAccess ipAccess,RequestBlocking requestBlocking,MessageTransform messageTransform,TrafficTag trafficTag){this(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,null);}
        public InterfaceInput(String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,
        AiRouting aiRouting,
        Cors cors,
        TrafficLimits trafficLimits,
        ResponseCache responseCache,
        TokenQuota tokenQuota,
        RequestValidation requestValidation,
        IpAccess ipAccess,
        RequestBlocking requestBlocking,
        MessageTransform messageTransform){this(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,null);}
        public InterfaceInput(String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,
        AiRouting aiRouting,
        Cors cors,
        TrafficLimits trafficLimits,
        ResponseCache responseCache,
        TokenQuota tokenQuota,
        RequestValidation requestValidation,
        IpAccess ipAccess,
        RequestBlocking requestBlocking){this(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,null);}
        public InterfaceInput(String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors,TrafficLimits trafficLimits,ResponseCache responseCache,TokenQuota tokenQuota,RequestValidation requestValidation){this(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,null,null);}
        public InterfaceInput(String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors,TrafficLimits trafficLimits,ResponseCache responseCache,TokenQuota tokenQuota){this(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,null);}
        public InterfaceInput(String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors,TrafficLimits trafficLimits,ResponseCache responseCache){this(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,null);}
        public InterfaceInput(String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors,TrafficLimits trafficLimits){this(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,null);}
        public InterfaceInput(String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors){this(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,null);}
        public InterfaceInput(String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting){this(key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,null);}
        public InterfaceInput(String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe){this(key,path,protocol,upstreamId,upstreamPath,probe,null);}
    }
    public record Interface(String interfaceId,String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) AiRouting aiRouting,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Cors cors,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) TrafficLimits trafficLimits,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) ResponseCache responseCache,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) TokenQuota tokenQuota,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) RequestValidation requestValidation,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) IpAccess ipAccess,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) RequestBlocking requestBlocking,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) MessageTransform messageTransform,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) TrafficTag trafficTag,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) ErrorResponse errorResponse,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) StaticResponse staticResponse,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) McpMetadata mcpMetadata,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) RestMcp restMcp,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) LocalRateLimit localRateLimit,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) DataMasking dataMasking,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) PathRewrite pathRewrite,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) OperationScope operation,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) ChatThinking chatThinking,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String upstreamModel,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String nativeAiProvider,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) List<NativeModelTarget> nativeModelTargets) {
        public Interface(String interfaceId,String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,
        AiRouting aiRouting,
        Cors cors,
        TrafficLimits trafficLimits,
        ResponseCache responseCache,
        TokenQuota tokenQuota,
        RequestValidation requestValidation,
        IpAccess ipAccess,
        RequestBlocking requestBlocking,
        MessageTransform messageTransform,
        TrafficTag trafficTag,
        ErrorResponse errorResponse,
        StaticResponse staticResponse,
        McpMetadata mcpMetadata,
        RestMcp restMcp,
        LocalRateLimit localRateLimit,
        DataMasking dataMasking,
        PathRewrite pathRewrite,
        OperationScope operation,
        ChatThinking chatThinking,
        String upstreamModel,
        String nativeAiProvider) {
            this(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,mcpMetadata,restMcp,localRateLimit,dataMasking,pathRewrite,operation,chatThinking,upstreamModel,nativeAiProvider,null);
        }
        public Interface(String interfaceId,String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,
                         AiRouting aiRouting,Cors cors,TrafficLimits trafficLimits,ResponseCache responseCache,TokenQuota tokenQuota,
                         RequestValidation requestValidation,IpAccess ipAccess,RequestBlocking requestBlocking,MessageTransform messageTransform,
                         TrafficTag trafficTag,ErrorResponse errorResponse,StaticResponse staticResponse,McpMetadata mcpMetadata,RestMcp restMcp,
                         LocalRateLimit localRateLimit,DataMasking dataMasking,PathRewrite pathRewrite,OperationScope operation,ChatThinking chatThinking,String upstreamModel) {
            this(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,
                 requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,mcpMetadata,restMcp,localRateLimit,dataMasking,pathRewrite,operation,chatThinking,upstreamModel,null);
        }
        public Interface(String interfaceId, String key, String path, CapturePlans.Protocol protocol, String upstreamId, String upstreamPath, Probe probe, AiRouting aiRouting, Cors cors, TrafficLimits trafficLimits, ResponseCache responseCache, TokenQuota tokenQuota, RequestValidation requestValidation, IpAccess ipAccess, RequestBlocking requestBlocking, MessageTransform messageTransform, TrafficTag trafficTag, ErrorResponse errorResponse, StaticResponse staticResponse, McpMetadata mcpMetadata, RestMcp restMcp, LocalRateLimit localRateLimit, DataMasking dataMasking, PathRewrite pathRewrite, OperationScope operation, ChatThinking chatThinking) {
            this(interfaceId, key, path, protocol, upstreamId, upstreamPath, probe, aiRouting, cors, trafficLimits, responseCache, tokenQuota, requestValidation, ipAccess, requestBlocking, messageTransform, trafficTag, errorResponse, staticResponse, mcpMetadata, restMcp, localRateLimit, dataMasking, pathRewrite, operation, chatThinking, null);
        }
        public Interface(String interfaceId, String key, String path, CapturePlans.Protocol protocol, String upstreamId, String upstreamPath, Probe probe, AiRouting aiRouting, Cors cors, TrafficLimits trafficLimits, ResponseCache responseCache, TokenQuota tokenQuota, RequestValidation requestValidation, IpAccess ipAccess, RequestBlocking requestBlocking, MessageTransform messageTransform, TrafficTag trafficTag, ErrorResponse errorResponse, StaticResponse staticResponse, McpMetadata mcpMetadata, RestMcp restMcp, LocalRateLimit localRateLimit, DataMasking dataMasking, PathRewrite pathRewrite, OperationScope operation) {
            this(interfaceId, key, path, protocol, upstreamId, upstreamPath, probe, aiRouting, cors, trafficLimits, responseCache, tokenQuota, requestValidation, ipAccess, requestBlocking, messageTransform, trafficTag, errorResponse, staticResponse, mcpMetadata, restMcp, localRateLimit, dataMasking, pathRewrite, operation, null);
        }
        public Interface(String interfaceId,String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors,TrafficLimits trafficLimits,ResponseCache responseCache,TokenQuota tokenQuota,RequestValidation requestValidation,IpAccess ipAccess,RequestBlocking requestBlocking,MessageTransform messageTransform,TrafficTag trafficTag,ErrorResponse errorResponse,StaticResponse staticResponse,McpMetadata mcpMetadata,RestMcp restMcp,LocalRateLimit localRateLimit,DataMasking dataMasking,PathRewrite pathRewrite){this(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,mcpMetadata,restMcp,localRateLimit,dataMasking,pathRewrite,null);}
        public Interface withOperation(OperationScope scope){return new Interface(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,mcpMetadata,restMcp,localRateLimit,dataMasking,pathRewrite,scope,chatThinking,upstreamModel,nativeAiProvider,nativeModelTargets);}
        Interface withChatThinking(ChatThinking settings) {
            return new Interface(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,
                    responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,
                    staticResponse,mcpMetadata,restMcp,localRateLimit,dataMasking,pathRewrite,operation,settings,upstreamModel,nativeAiProvider,nativeModelTargets);
        }
        public Interface(String interfaceId,String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors,TrafficLimits trafficLimits,ResponseCache responseCache,TokenQuota tokenQuota,RequestValidation requestValidation,IpAccess ipAccess,RequestBlocking requestBlocking,MessageTransform messageTransform,TrafficTag trafficTag,ErrorResponse errorResponse,StaticResponse staticResponse,McpMetadata mcpMetadata,RestMcp restMcp){this(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,mcpMetadata,restMcp,null,null,null);}
        public Interface withLocalRateLimit(LocalRateLimit value){return new Interface(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,mcpMetadata,restMcp,value,dataMasking,pathRewrite,operation,chatThinking,upstreamModel,nativeAiProvider,nativeModelTargets);}
        public Interface withDataMasking(DataMasking value){return new Interface(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,mcpMetadata,restMcp,localRateLimit,value,pathRewrite,operation,chatThinking,upstreamModel,nativeAiProvider,nativeModelTargets);}
        public Interface withPathRewrite(PathRewrite value){return new Interface(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,mcpMetadata,restMcp,localRateLimit,dataMasking,value,operation,chatThinking,upstreamModel,nativeAiProvider,nativeModelTargets);}

        public Interface withRestMcp(RestMcp value){return new Interface(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,mcpMetadata,value,localRateLimit,dataMasking,pathRewrite,operation,chatThinking,upstreamModel,nativeAiProvider,nativeModelTargets);}
        public Interface(String interfaceId,String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe, AiRouting aiRouting, Cors cors, TrafficLimits trafficLimits, ResponseCache responseCache, TokenQuota tokenQuota, RequestValidation requestValidation, IpAccess ipAccess, RequestBlocking requestBlocking, MessageTransform messageTransform, TrafficTag trafficTag, ErrorResponse errorResponse, StaticResponse staticResponse, McpMetadata mcpMetadata){this(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,mcpMetadata,null);}
        public Interface(String interfaceId,String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors,TrafficLimits trafficLimits,ResponseCache responseCache,TokenQuota tokenQuota,RequestValidation requestValidation,IpAccess ipAccess,RequestBlocking requestBlocking,MessageTransform messageTransform,TrafficTag trafficTag,ErrorResponse errorResponse,StaticResponse staticResponse){this(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,staticResponse,null);}
        public Interface(String interfaceId,String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors,TrafficLimits trafficLimits,ResponseCache responseCache,TokenQuota tokenQuota,RequestValidation requestValidation,IpAccess ipAccess,RequestBlocking requestBlocking,MessageTransform messageTransform,TrafficTag trafficTag,ErrorResponse errorResponse){this(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,errorResponse,null);}
        public Interface(String interfaceId,String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors,TrafficLimits trafficLimits,ResponseCache responseCache,TokenQuota tokenQuota,RequestValidation requestValidation,IpAccess ipAccess,RequestBlocking requestBlocking,MessageTransform messageTransform,TrafficTag trafficTag){this(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,trafficTag,null);}
        public Interface(String interfaceId,String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,
        AiRouting aiRouting,
        Cors cors,
        TrafficLimits trafficLimits,
        ResponseCache responseCache,
        TokenQuota tokenQuota,
        RequestValidation requestValidation,
        IpAccess ipAccess,
        RequestBlocking requestBlocking,
        MessageTransform messageTransform){this(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,messageTransform,null);}
        public Interface(String interfaceId,String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,
        AiRouting aiRouting,
        Cors cors,
        TrafficLimits trafficLimits,
        ResponseCache responseCache,
        TokenQuota tokenQuota,
        RequestValidation requestValidation,
        IpAccess ipAccess,
        RequestBlocking requestBlocking){this(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,ipAccess,requestBlocking,null);}
        public Interface(String interfaceId,String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors,TrafficLimits trafficLimits,ResponseCache responseCache,TokenQuota tokenQuota,RequestValidation requestValidation){this(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,requestValidation,null,null);}
        public Interface(String interfaceId,String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors,TrafficLimits trafficLimits,ResponseCache responseCache,TokenQuota tokenQuota){this(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,tokenQuota,null);}
        public Interface(String interfaceId,String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors,TrafficLimits trafficLimits,ResponseCache responseCache){this(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,responseCache,null);}
        public Interface(String interfaceId,String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors,TrafficLimits trafficLimits){this(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,trafficLimits,null);}
        public Interface(String interfaceId,String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting,Cors cors){this(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,cors,null);}
        public Interface(String interfaceId,String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe,AiRouting aiRouting){this(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,aiRouting,null);}
        public Interface(String interfaceId,String key,String path,CapturePlans.Protocol protocol,String upstreamId,String upstreamPath,Probe probe){this(interfaceId,key,path,protocol,upstreamId,upstreamPath,probe,null);}
    }
    public record Snapshot(List<Interface> interfaces) {}
    private static final JsonMapper JSON=JsonMapper.builder().build();
    static String encode(Object input){return JSON.writeValueAsString(input);}
    static Snapshot decode(String input){return JSON.readValue(input,Snapshot.class);}
    static void validate(List<InterfaceInput> interfaces) {
        if(interfaces==null||interfaces.isEmpty()||interfaces.size()>16)throw invalid("每能力必须声明1至16个接口");
        var keys=new HashSet<String>();
        for(var i:interfaces){
            if(i!=null){RouteCors.validate(i.cors());LocalRateLimitNative.validate(i.localRateLimit());DataMaskingNative.validate(i.dataMasking(),i);PathRewriteNative.validate(i.pathRewrite(),i);TrafficLimitNative.validate(i.trafficLimits(),i.protocol());ResponseCacheNative.validate(i.responseCache(),i.protocol());TokenQuotaNative.validate(i.tokenQuota(),i.protocol());RequestValidationNative.validate(i.requestValidation(),i.protocol());EntryProtectionNative.validate(i.ipAccess(),i.requestBlocking());if(i.requestBlocking()!=null&&EntryProtectionNative.nonempty(i.requestBlocking().bodyContains())&&(i.protocol()==null||!i.protocol().isHttp()))throw invalid("请求正文屏蔽仅支持HTTP接口");MessageTransformNative.validate(i.messageTransform(),i.protocol(),i.aiRouting()!=null);TrafficTagNative.validate(i.trafficTag());ErrorResponseNative.validate(i.errorResponse(),i.protocol(),i.messageTransform());StaticResponseNative.validate(i.staticResponse(),i.protocol(),i.probe(),i.messageTransform(),i.errorResponse(),i.responseCache());McpMetadataNative.validate(i.mcpMetadata(),i.protocol(),i.messageTransform());McpRestNative.validate(i.restMcp(),i.protocol(),i.probe());}
            if(i==null||i.key()==null||!i.key().matches("[A-Za-z][A-Za-z0-9._-]{0,63}")||!keys.add(i.key()))throw invalid("接口稳定标识无效或重复");
            if (i.chatThinking() != null) i.chatThinking().validate(i.protocol(), i.requestValidation());
            CapturePlans.validateRoute(i.path(),i.protocol());
            if(i.aiRouting()==null){
                if(i.upstreamId()==null||i.upstreamId().length()>64)throw invalid("必须选择上游");
                if(McpRestNative.perToolPaths(i.restMcp())){
                    if(i.upstreamPath()!=null || i.pathRewrite()!=null)
                        throw invalid("MCP 工具已各自指定 HTTP 路径，不能同时设置统一上游路径或路径改写");
                }else CapturePlans.validateRoute(i.upstreamPath(),i.protocol());
            }else validateAiRouting(i);
            LegacyMcpRevision.validateDraft(i);
            var probe=LegacyMcpRevision.isLegacy(i.protocol()) ? LegacyMcpRevision.probeMarker()
                : i.restMcp()==null?i.probe():McpRestNative.probeDefinition();
            validateProbe(probe,i.operation(),i.protocol());
            InterfaceContracts.validate(i,probe);
            if(i.operation()!=null)i.operation().validate(i.protocol(),probe);
        }
    }
    static void validateProbe(Probe probe){validateProbe(probe,null);}
    static void validateProbe(Probe probe,OperationScope operation){
        validateProbe(probe,operation,null);
    }
    static void validateProbe(Probe probe,OperationScope operation,CapturePlans.Protocol protocol){
        if(probe==null||!Boolean.TRUE.equals(probe.readOnly())||probe.method()==null
            ||!(operation!=null?probe.method().equals(operation.method()):Set.of("GET","POST").contains(probe.method()))
            ||probe.expectedStatus()==null||(protocol==CapturePlans.Protocol.OPENAI_REALTIME?probe.expectedStatus()!=101:probe.expectedStatus()<200||probe.expectedStatus()>299)
            ||probe.body()==null||probe.body().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>4096)
            throw invalid("必须声明至多4KiB、明确无副作用的上线检查请求");
        if(!probe.body().isBlank())try{JSON.readTree(probe.body());}catch(Exception e){throw invalid("探针正文必须是JSON");}
    }
    /** The interface source is the default; omitted tool sources inherit it. */
    static List<String> restUpstreamIds(String defaultId,RestMcp rest){
        if(rest==null||rest.tools()==null)return List.of(defaultId);
        var ids=new LinkedHashSet<String>();ids.add(defaultId);
        for(var tool:rest.tools())if(tool.upstreamId()!=null)ids.add(tool.upstreamId());
        return List.copyOf(ids);
    }
    /** Rebase explicit selections of the shared formal source onto a separate shared trial source. */
    static RestMcp omitRedundantRestUpstreams(String defaultId,RestMcp rest){
        if(rest==null||rest.tools()==null||rest.tools().stream().noneMatch(tool->defaultId.equals(tool.upstreamId())))return rest;
        return new RestMcp(null,null,null,rest.tools().stream().map(tool->defaultId.equals(tool.upstreamId())
            ?new RestMcpTool(tool.name(),tool.description(),tool.path(),tool.arguments()):tool).toList());
    }
    static List<String> upstreamIds(Interface i){return i.aiRouting()==null?restUpstreamIds(i.upstreamId(),i.restMcp()):i.aiRouting().deployments().stream().map(AiDeployment::upstreamId).distinct().toList();}
    static void validateAiRouting(InterfaceInput i){
        var pool=i.aiRouting();
        AiDynamicNative.validate(pool,i.messageTransform());
        if(pool.sessionAffinity()!=null&&pool.sessionAffinity().enabled()==null)throw invalid("会话亲和开关必须明确true或false");
        if(i.protocol()!=CapturePlans.Protocol.MODEL||i.upstreamId()!=null||i.upstreamPath()!=null||!i.path().endsWith("/v1/chat/completions"))throw invalid("AI部署池仅支持MODEL聊天接口，不可混用单上游字段");
        if(pool.logicalModel()==null||!pool.logicalModel().matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}")||pool.deployments()==null||pool.deployments().isEmpty()||pool.deployments().size()>16)throw invalid("必须声明逻辑模型及1至16个部署");
        var ids=new HashSet<String>();String path=null;int total=0;
        for(var d:pool.deployments()){
            if(d==null||d.deploymentId()==null||!d.deploymentId().matches("[A-Za-z][A-Za-z0-9_-]{0,31}")||!ids.add(d.deploymentId())||d.upstreamId()==null||d.upstreamId().isBlank()||d.upstreamId().length()>64||d.upstreamModel()==null||!d.upstreamModel().matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}")||d.weight()==null||d.weight()<1||d.weight()>100)throw invalid("部署标识、上游、模型或权重无效");
            CapturePlans.validateRoute(d.upstreamPath(),i.protocol());
            if(!d.upstreamPath().endsWith("/v1/chat/completions")||path!=null&&!path.equals(d.upstreamPath()))throw invalid("首期部署池的转发路径必须相同且为聊天接口");
            path=d.upstreamPath();total+=d.weight();
        }
        if(total!=100)throw invalid("部署权重之和必须为100");
        if(pool.primaryDeploymentId()!=null&&(!ids.contains(pool.primaryDeploymentId())||pool.loadBalancing()!=null))throw invalid("主备模式需要选定一个现有主部署，请先关闭空闲优先调度");
        if(i.probe()==null||!"POST".equals(i.probe().method()))throw invalid("AI部署池必须声明POST生效探针");
        try{if(!pool.logicalModel().equals(JSON.readTree(i.probe().body()).path("model").asText()))throw invalid("生效探针必须使用部署池逻辑模型");}catch(ApiException e){throw e;}catch(Exception e){throw invalid("生效探针正文必须包含逻辑模型");}
    }
    static ApiException invalid(String message){return new ApiException(422,"INVALID_CAPABILITY_CONFIG",message);}
}
