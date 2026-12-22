FROM nginx:1.31.9-trixie

LABEL maintainer="dedicatedcode"
LABEL org.opencontainers.image.source="https://github.com/dedicatedcode/reitti"
LABEL org.opencontainers.image.description="Reitti Tile Cache - nginx-based caching proxy for map tiles"
LABEL org.opencontainers.image.licenses="AGPL-3.0"

RUN mkdir -p /var/cache/nginx/custom /var/cache/nginx/panoramax /var/cache/nginx/enhancements

COPY nginx.conf.template /etc/nginx/nginx.conf.template
COPY entrypoint.sh /custom-entrypoint.sh
RUN chmod +x /custom-entrypoint.sh

EXPOSE 80

HEALTHCHECK --interval=10s --timeout=5s --start-period=5s --retries=5 \
  CMD curl -f -s -o /dev/null -H "X-Reitti-Upstream-Url: https://tiles.dedicatedcode.com" http://localhost/custom/planet/latest/0/0/0.pbf || exit 1

ENTRYPOINT ["/custom-entrypoint.sh"]
CMD ["nginx", "-g", "daemon off;"]