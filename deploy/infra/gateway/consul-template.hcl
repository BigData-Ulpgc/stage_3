# Consul tells consul-template about a change at once (blocking queries); it rewrites nginx.conf
# and sends nginx a SIGHUP: a reload that does not cut the requests in progress.

consul {
  retry {
    # Never give up: without this, 12 failures stop consul-template, and nginx with it. While
    # Consul is down, nginx keeps routing to the last pool it knew.
    attempts    = 0
    max_backoff = "5s"
  }
}

template {
  source      = "/etc/gateway/nginx.conf.ctmpl"
  destination = "/etc/nginx/nginx.conf"
}

exec {
  command       = ["nginx", "-g", "daemon off;"]
  reload_signal = "SIGHUP"
  kill_signal   = "SIGQUIT"
  kill_timeout  = "10s"
}
