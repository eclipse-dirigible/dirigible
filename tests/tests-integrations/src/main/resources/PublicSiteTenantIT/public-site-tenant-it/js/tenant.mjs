import { response } from "@aerokit/sdk/http";

const Tenant = Java.type("org.eclipse.dirigible.sdk.core.Tenant");

response.setContentType("text/plain");
response.print(Tenant.getId());
