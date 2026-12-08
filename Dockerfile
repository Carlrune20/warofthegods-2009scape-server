# Starting out with the openjdk-11-slim image
FROM maven:3-openjdk-11-slim

# Set working directory to /app
WORKDIR /app

# Copy all sources etc
COPY . .

# Make sure ./run has permissions
RUN chmod +x run

# docker-compose mounts ./config over Server/worldprops, which hides the default config: keep a copy outside it
RUN cp Server/worldprops/default.conf /app/default.conf.dist

# Put the default config in ./config if it has none, download the cache first if Server/data/cache only holds
# Git LFS placeholders, then run
CMD ["sh", "-c", "[ -f Server/worldprops/default.conf ] || cp /app/default.conf.dist Server/worldprops/default.conf; java scripts/FetchCache.java && ./run"]
