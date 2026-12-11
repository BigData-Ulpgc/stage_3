# The gateway (DP-06): nginx, and consul-template rewriting its list of search workers.
FROM hashicorp/consul-template:0.39 AS consul-template

FROM nginx:1.28-alpine
COPY --from=consul-template /bin/consul-template /usr/local/bin/consul-template
COPY consul-template.hcl nginx.conf.ctmpl /etc/gateway/
EXPOSE 8080
# CONSUL_HTTP_ADDR (host:port) says where Consul is.
ENTRYPOINT ["consul-template", "-config=/etc/gateway/consul-template.hcl"]
