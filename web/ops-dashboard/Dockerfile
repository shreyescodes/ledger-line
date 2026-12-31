# Built with Node, served without it: the image has nginx and the finished files, no npm.
#   docker build web/ops-dashboard
FROM node:26.13.1-alpine AS build
WORKDIR /app
ENV CI=true
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
RUN npm run build

FROM nginx:1.30.9-alpine-slim
# Pick up OS security fixes that landed after the base image was built.
RUN apk upgrade --no-cache \
    && rm /etc/nginx/conf.d/default.conf \
    && chown nginx /etc/nginx/conf.d
COPY nginx/nginx.conf nginx/api.conf /etc/nginx/
COPY nginx/dashboard.conf.template /etc/nginx/templates/dashboard.conf.template
COPY --from=build /app/dist /usr/share/nginx/html

# Asks the network's own DNS server for the services, again and again, so they may move.
ENV NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1
# Where the browser signs in. The page may send requests there and to its own origin only.
ENV DASHBOARD_OIDC_ORIGIN=http://localhost:8180
USER nginx
EXPOSE 5173
