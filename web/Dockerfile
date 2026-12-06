# DocPilot web app (ADR-0010): built with Node, served by nginx, which also proxies /api to the API so the browser
# sees a single origin (refresh cookie, no CORS).
FROM node:26.13.0-alpine3.23 AS build
WORKDIR /web
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY . .
RUN npm run build

FROM nginx:1.31-alpine
# Runs as the unprivileged nginx user: pid and temp files live in /tmp, the config is rendered into conf.d
RUN rm -f /etc/nginx/conf.d/default.conf /docker-entrypoint.d/10-listen-on-ipv6-by-default.sh \
    && chown -R nginx:nginx /etc/nginx/conf.d /var/cache/nginx
COPY nginx/nginx.conf /etc/nginx/nginx.conf
COPY nginx/security-headers.conf /etc/nginx/snippets/security-headers.conf
COPY nginx/default.conf.template /etc/nginx/templates/default.conf.template
COPY --from=build /web/dist /usr/share/nginx/html
ENV DOCPILOT_API_UPSTREAM=docpilot-api:8080
# The image's nginx user, numeric so Kubernetes can verify runAsNonRoot
USER 101:101
EXPOSE 8080
