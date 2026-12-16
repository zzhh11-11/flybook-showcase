// Expose selected environment variables as Nginx variables via njs.
// This file is loaded by ngx_http_js_module and used in js_set directives.

function getAiServiceUrl() {
    return process.env.AI_SERVICE_URL || "";
}

// AI service API key, injected as X-API-Key on the locations that proxy
// directly to the AI service (bypassing the gateway).
//
// Why this is needed: ai-server AuthMiddleware protects /api/search,
// /api/rag, /api/pricing, ... and _verify_api_key() requires the X-API-Key
// header whenever settings.api_key is non-empty. Those locations bypass the
// gateway, and the gateway never injects the key either, so without this the
// browser-facing NL search returns 401 as soon as AI_SERVICE_API_KEY is set
// (which the ai-server itself recommends for production).
function getAiServiceApiKey() {
    return process.env.AI_SERVICE_API_KEY || "";
}

export default { getAiServiceUrl, getAiServiceApiKey };
